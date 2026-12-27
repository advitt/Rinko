//! The only file authority is a directory granted by the host to this component.
//! UI requests select generated targets. URLs, filenames and writes stay in Rust.
use super::{host, releases::Feed, rintawa::engine::files as fs};
use serde::Deserialize;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::io::{self, Cursor, Read, Seek, SeekFrom, Write};
use zip::{ZipArchive, ZipWriter, write::SimpleFileOptions};
type Result<T> = std::result::Result<T, &'static str>;
const MC: &str = "1.21.1";
const LOADER: &str = "0.16.14";
const BLOCK: usize = 128 * 1024;

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "lowercase", deny_unknown_fields)]
pub enum Operation {
    Roots,
    Pick,
    Selection,
    Targets {
        root: String,
    },
    Preview {
        root: String,
        target: usize,
        id: u64,
        name: String,
    },
    Confirm {
        ticket: u32,
    },
    Status {
        ticket: u32,
    },
}

#[derive(Clone)]
pub(super) struct Source {
    pub id: &'static str,
    pub version: String,
    pub size: usize,
    pub url: String,
    pub digest: String,
}
impl Source {
    fn name(&self) -> String {
        format!("{}-{}.jar", self.id, self.version)
    }
    fn all(rinko: Source) -> Vec<Self> {
        vec![rinko, Self{id:"byakushiki",version:"0.2.5".into(),size:4094456,
            url:"https://github.com/advitt/Byakushiki/releases/download/v0.2.5/byakushiki-0.2.5.jar".into(),
            digest:"sha256:84bc616b6e2bc585d91e10252dfbaeabd936b217f95561a29b93a06b3e7efe33".into()},
            Self{id:"fabric-api",version:"0.116.9+1.21.1".into(),size:2425600,
            url:"https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.116.9+1.21.1/fabric-api-0.116.9+1.21.1.jar".into(),
            digest:"sha256:462d688976d93e61658d3045e660db20c2a7c2c912b22a6926db22c8c23321ef".into()}]
    }
}

fn reason(e: fs::Error) -> &'static str {
    match e {
        fs::Error::AccessDenied => "folder-denied",
        fs::Error::NotFound => "folder-missing",
        fs::Error::AlreadyExists => "exists",
        fs::Error::TooLarge => "too-large",
        _ => "file-error",
    }
}
fn join(a: &str, b: &str) -> String {
    if a.is_empty() {
        b.into()
    } else if b.is_empty() {
        a.into()
    } else {
        format!("{a}/{b}")
    }
}
fn valid_name(s: &str) -> bool {
    !s.is_empty()
        && s.chars().count() <= 48
        && s == s.trim()
        && !s.starts_with('.')
        && !s.ends_with('.')
        && s.chars().all(|c| c.is_alphanumeric() || " -_.".contains(c))
}
fn entries(root: &str, path: &str) -> Result<Vec<String>> {
    let mut list = vec![];
    loop {
        let page = fs::list_directory(root, path, list.len() as u32, 128).map_err(reason)?;
        let end = page.len() < 128;
        list.extend(page);
        if list.len() > 4096 {
            return Err("too-many");
        }
        if end {
            list.sort();
            return Ok(list);
        }
    }
}
fn meta(root: &str, path: &str) -> Result<Option<fs::Info>> {
    match fs::metadata(root, path) {
        Ok(i) => Ok(Some(i)),
        Err(fs::Error::NotFound) => Ok(None),
        Err(e) => Err(reason(e)),
    }
}
fn dir(root: &str, path: &str) -> bool {
    matches!(fs::metadata(root,path),Ok(i) if i.kind==fs::Kind::Directory)
}
fn vacant(root: &str, path: &str) -> Result<()> {
    if meta(root, path)?.is_some() {
        return Err("exists");
    }
    Ok(())
}
fn root_label(root: &str) -> Result<String> {
    fs::roots()
        .map_err(reason)?
        .into_iter()
        .find(|r| r.id == root && r.modify && !r.unrestricted)
        .map(|r| r.label)
        .ok_or("folder-denied")
}

#[derive(Clone, Copy, PartialEq, serde::Serialize)]
#[serde(rename_all = "lowercase")]
enum Mode {
    Existing,
    Prism,
    Folder,
    Modrinth,
    Curse,
}
#[derive(Clone)]
struct Target {
    title: String,
    path: String,
    mode: Mode,
    instance: String,
}
impl Target {
    fn pack(&self) -> bool {
        matches!(self.mode, Mode::Modrinth | Mode::Curse)
    }
    fn view(&self) -> Value {
        json!({"title":self.title,"mode":self.mode,"create":self.mode!=Mode::Existing,"archive":self.pack()})
    }
}
fn discover(root: &str) -> Result<Vec<Target>> {
    let label = root_label(root)?;
    let mut result = Vec::new();
    let mut add = |title: String, path: String, instance: String| {
        if !result.iter().any(|t: &Target| t.path == path) {
            result.push(Target {
                title,
                path,
                instance,
                mode: Mode::Existing,
            });
        }
    };
    if label.eq_ignore_ascii_case("mods") {
        add(label, "".into(), "".into());
        return Ok(result);
    }
    let game = |base: &str| {
        [".minecraft", "minecraft"]
            .into_iter()
            .map(|s| join(base, s))
            .find(|s| dir(root, s))
    };
    let container = ["instances", "profiles", "installations"]
        .iter()
        .any(|n| label.eq_ignore_ascii_case(n));
    let bases = [
        "instances",
        "Instances",
        "profiles",
        "Profiles",
        "installations",
    ];
    let mut parents = vec![];
    for base in bases {
        if dir(root, base) && !parents.iter().any(|n: &&str| n.eq_ignore_ascii_case(base)) {
            parents.push(base);
        }
    }
    let direct =
        dir(root, "mods") || label == ".minecraft" || label == "minecraft" || dir(root, "saves");
    if direct {
        add(label.clone(), "mods".into(), "".into());
    }
    if let Some(sub) = game("") {
        add(format!("{label} / {sub}"), join(&sub, "mods"), "".into());
    } else if meta(root, "mmc-pack.json")?.is_some() {
        add(label.clone(), ".minecraft/mods".into(), "".into());
    }
    if container || (parents.is_empty() && !direct) {
        parents.push("")
    }
    for base in &parents {
        let children = entries(root, base)?;
        if children.len() > 512 {
            return Err("too-many");
        }
        for child in children {
            let path = join(base, &child);
            if !dir(root, &path) || child == "rinko-backups" {
                continue;
            }
            let sub = game(&path).or_else(|| {
                if dir(root, &join(&path, "mods")) || dir(root, &join(&path, "saves")) {
                    Some(path.clone())
                } else if fs::metadata(root, &join(&path, "mmc-pack.json")).is_ok() {
                    Some(join(&path, ".minecraft"))
                } else {
                    None
                }
            });
            if let Some(game) = sub {
                add(child, join(&game, "mods"), path);
            }
        }
    }
    if !container && parents.iter().all(|n| n.is_empty()) && result.is_empty() {
        result.push(Target {
            title: format!("{label} / mods"),
            path: "mods".into(),
            instance: String::new(),
            mode: Mode::Existing,
        });
    }
    let base = parents
        .iter()
        .find(|n| n.eq_ignore_ascii_case("instances"))
        .copied()
        .unwrap_or("");
    if result.len() > 256 {
        return Err("too-many");
    }
    for mode in [Mode::Prism, Mode::Folder, Mode::Modrinth, Mode::Curse] {
        result.push(Target {
            title: String::new(),
            path: base.into(),
            mode,
            instance: "".into(),
        });
    }
    Ok(result)
}

fn check_instance(root: &str, base: &str) -> Result<()> {
    let path = join(base, "mmc-pack.json");
    let Some(info) = meta(root, &path)? else {
        return Ok(());
    };
    if info.size > 262144 || info.size == 0 {
        return Err("incompatible");
    }
    let b = fs::read_at(root, &path, 0, info.size as u32).map_err(reason)?;
    let info: Value = serde_json::from_slice(&b).map_err(|_| "incompatible")?;
    check_pack(&info)
}
fn check_pack(info: &Value) -> Result<()> {
    let rows = info["components"].as_array().ok_or("incompatible")?;
    let ver = |id: &str| {
        rows.iter()
            .find(|r| r["uid"] == id)
            .and_then(|v| v["version"].as_str())
    };
    let loader = ver("net.fabricmc.fabric-loader").ok_or("incompatible")?;
    let nums = loader
        .split('.')
        .map(str::parse::<u32>)
        .collect::<std::result::Result<Vec<_>, _>>()
        .map_err(|_| "incompatible")?;
    if ver("net.minecraft") != Some(MC) || nums.as_slice() < &[0u32, 16, 7][..] {
        return Err("incompatible");
    }
    Ok(())
}

// A seekable view over the host's bounded reads. No need to load an entire mod
// to inspect its central directory and fabric.mod.json.
struct LocalJar<'a> {
    root: &'a str,
    path: &'a str,
    size: u64,
    pos: u64,
    base: u64,
    buf: Vec<u8>,
}
impl Seek for LocalJar<'_> {
    fn seek(&mut self, at: SeekFrom) -> io::Result<u64> {
        let p = match at {
            SeekFrom::Start(n) => Some(n),
            SeekFrom::End(n) => self.size.checked_add_signed(n),
            SeekFrom::Current(n) => self.pos.checked_add_signed(n),
        };
        self.pos = p.ok_or(io::ErrorKind::InvalidInput)?;
        Ok(self.pos)
    }
}
impl Read for LocalJar<'_> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        if self.pos >= self.size || out.is_empty() {
            return Ok(0);
        }
        if self.pos < self.base || self.pos - self.base >= self.buf.len() as u64 {
            self.base = self.pos;
            self.buf = fs::read_at(self.root, self.path, self.pos, 65536)
                .map_err(|_| io::ErrorKind::Other)?;
        }
        let mut src = &self.buf[(self.pos - self.base) as usize..];
        let n = src.read(out)?;
        self.pos += n as u64;
        Ok(n)
    }
}
#[derive(Deserialize)]
struct Mod {
    id: String,
    version: String,
    #[serde(default)]
    depends: Value,
}
fn manifest<R: Read + Seek>(r: R) -> Result<Option<Mod>> {
    let mut z = ZipArchive::new(r).map_err(|_| "bad-jar")?;
    if z.index_for_name("fabric.mod.json").is_none() {
        return Ok(None);
    }
    let f = z.by_name("fabric.mod.json").map_err(|_| "bad-jar")?;
    if f.size() > 262144 {
        return Err("bad-jar");
    }
    let mut data = vec![];
    f.take(262145)
        .read_to_end(&mut data)
        .map_err(|_| "bad-jar")?;
    if data.len() > 262144 {
        return Err("bad-jar");
    }
    serde_json::from_slice(data.strip_prefix(&[239, 187, 191]).unwrap_or(&data))
        .map(Some)
        .map_err(|_| "bad-jar")
}
fn verify(file: &Source, bytes: &[u8]) -> Result<()> {
    let m = manifest(Cursor::new(bytes))?.ok_or("bad-jar")?;
    if m.id != file.id
        || m.version != file.version
        || (file.id == "rinko"
            && (m.depends.get("byakushiki").is_none()
                || m.depends.get("tungstenbot").is_some()
                || m.depends["minecraft"] != MC))
    {
        return Err("bad-jar");
    }
    Ok(())
}

#[derive(PartialEq, Eq, Debug)]
struct Stamp {
    name: String,
    size: u64,
    modified: Option<u64>,
}
fn snapshot(root: &str, folder: &str) -> Result<Vec<Stamp>> {
    if meta(root, folder)?.is_none() {
        return Ok(Vec::new());
    }
    let mut out = vec![];
    for name in entries(root, folder)? {
        if name.to_ascii_lowercase().ends_with(".jar") {
            let info = fs::metadata(root, &join(folder, &name)).map_err(reason)?;
            if info.kind == fs::Kind::File {
                out.push(Stamp {
                    name,
                    size: info.size,
                    modified: info.modified_ms,
                });
            }
        }
    }
    Ok(out)
}

struct Plan {
    root: String,
    title: String,
    target: Target,
    name: String,
    mods: String,
    dest: String,
    stamps: Vec<Stamp>,
    old: Vec<String>,
    kept: Vec<String>,
    needed: Vec<Source>,
    scan: usize,
    hash: Sha256,
    offset: usize,
    inspecting: Option<Mod>,
}
impl Plan {
    fn new(root: String, target: Target, name: String, rinko: Source) -> Result<Self> {
        let label = root_label(&root)?;
        let mut dest = target.path.clone();
        let mut mods = dest.clone();
        let mut stamps = vec![];
        if target.mode == Mode::Existing {
            check_instance(&root, &target.instance)?;
            stamps = snapshot(&root, &mods)?;
        } else {
            if !valid_name(&name) {
                return Err("invalid-name");
            }
            dest = join(&dest, &name);
            match target.mode {
                Mode::Prism => mods = join(&dest, ".minecraft/mods"),
                Mode::Folder => mods = join(&dest, "mods"),
                Mode::Modrinth => dest.push_str(".mrpack"),
                Mode::Curse => dest.push_str(".zip"),
                _ => unreachable!(),
            }
            vacant(&root, &dest)?;
        }
        let title = join(&label, if target.pack() { &dest } else { &mods });
        Ok(Self {
            root,
            title,
            target,
            name,
            mods,
            dest,
            stamps,
            old: vec![],
            kept: vec![],
            needed: Source::all(rinko),
            scan: 0,
            hash: Sha256::new(),
            offset: 0,
            inspecting: None,
        })
    }
    fn scan_one(&mut self) -> Result<bool> {
        let Some(stamp) = self.stamps.get(self.scan) else {
            for source in &self.needed {
                if !self.old.iter().any(|s| s == &source.name())
                    && self.target.mode == Mode::Existing
                {
                    vacant(&self.root, &join(&self.mods, &source.name()))?;
                }
            }
            return Ok(true);
        };
        let path = join(&self.mods, &stamp.name);
        let reader = LocalJar {
            root: &self.root,
            path: &path,
            size: stamp.size,
            pos: 0,
            base: 0,
            buf: vec![],
        };
        let info = match self.inspecting.take() {
            Some(m) => Some(m),
            None => manifest(reader)?,
        };
        if let Some(m) = info {
            let id = if m.id == "tungstenbot" {
                "byakushiki"
            } else {
                &m.id
            };
            if id == "fabric-api" {
                if !m.version.ends_with("+1.21.1") || !self.needed.iter().any(|s| s.id == id) {
                    return Err("fabric-conflict");
                }
                self.needed.retain(|s| s.id != id);
                self.kept.push(stamp.name.clone());
            } else if id == "rinko" || id == "byakushiki" {
                let mut same = false;
                if let Some(want) = self
                    .needed
                    .iter()
                    .find(|s| s.id == m.id && s.version == m.version && s.size as u64 == stamp.size)
                {
                    let n = BLOCK.min(want.size - self.offset);
                    let bytes = fs::read_at(&self.root, &path, self.offset as u64, n as u32)
                        .map_err(reason)?;
                    if bytes.len() != n {
                        return Err("changed");
                    }
                    self.hash.update(bytes);
                    self.offset += n;
                    if self.offset < want.size {
                        self.inspecting = Some(m);
                        return Ok(false);
                    }
                    same = format!("sha256:{:x}", std::mem::take(&mut self.hash).finalize())
                        == want.digest;
                    self.offset = 0;
                }
                if same {
                    self.needed.retain(|s| s.id != id);
                    self.kept.push(stamp.name.clone());
                } else {
                    self.old.push(stamp.name.clone());
                }
            }
        }
        self.scan += 1;
        Ok(false)
    }
    fn preview(&self) -> Value {
        json!({"phase":"ready","path":self.title,"install":self.needed.iter().map(Source::name).collect::<Vec<_>>(),
        "keep":self.kept,"backup":self.old,"archive":self.target.pack()})
    }
    fn check(&self) -> Result<()> {
        root_label(&self.root)?;
        if self.target.mode != Mode::Existing {
            return vacant(&self.root, &self.dest);
        }
        check_instance(&self.root, &self.target.instance)?;
        if snapshot(&self.root, &self.mods)? != self.stamps {
            return Err("changed");
        }
        Ok(())
    }
    fn archive(&self, bytes: &[Vec<u8>]) -> Result<Vec<u8>> {
        let mr = self.target.mode == Mode::Modrinth;
        let version = &self.needed[0].version;
        let (filename, doc) = if mr {
            (
                "modrinth.index.json",
                json!({"formatVersion":1,"game":"minecraft","versionId":version,"name":self.name,
        "files":[],"dependencies":{"minecraft":MC,"fabric-loader":LOADER}}),
            )
        } else {
            (
                "manifest.json",
                json!({"minecraft":{"version":MC,"modLoaders":[{"id":format!("fabric-{LOADER}"),"primary":true}]},
        "manifestType":"minecraftModpack","manifestVersion":1,"name":self.name,"version":version,"author":"Rinko","overrides":"overrides"}),
            )
        };
        let capacity = bytes.iter().map(Vec::len).sum::<usize>() + 4096;
        let mut zip = ZipWriter::new(Cursor::new(Vec::with_capacity(capacity)));
        let options =
            SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
        let mut add = |name: String, data: &[u8]| -> Result<()> {
            zip.start_file(name, options).map_err(|_| "file-error")?;
            zip.write_all(data).map_err(|_| "file-error")
        };
        add(filename.into(), doc.to_string().as_bytes())?;
        for (src, jar) in self.needed.iter().zip(bytes) {
            add(join("overrides/mods", &src.name()), jar)?;
        }
        Ok(zip.finish().map_err(|_| "file-error")?.into_inner())
    }
    fn commit(&self, bytes: &[Vec<u8>]) -> Result<String> {
        if bytes.len() != self.needed.len() {
            return Err("incomplete");
        }
        self.check()?;
        let mut tx = Transaction {
            root: &self.root,
            created: vec![],
            moved: vec![],
        };
        let mut backup = String::new();
        let result = (|| {
            if self.target.pack() {
                tx.new_file(&self.dest, &self.archive(bytes)?)?;
                return Ok(());
            }
            if self.target.mode != Mode::Existing {
                tx.mkdir(&self.dest)?;
            }
            tx.ensure(&self.mods)?;
            if !self.old.is_empty() {
                tx.ensure("rinko-backups")?;
                backup = format!(
                    "rinko-backups/{}",
                    host::unix_millis().map_err(|_| "file-error")?
                );
                tx.mkdir(&backup)?;
                for name in &self.old {
                    let src = join(&self.mods, name);
                    let dst = join(&backup, &format!("{name}.bak"));
                    vacant(&self.root, &dst)?;
                    fs::rename(&self.root, &src, &dst).map_err(reason)?;
                    tx.moved.push((src, dst));
                }
            }
            for (src, data) in self.needed.iter().zip(bytes) {
                tx.new_file(&join(&self.mods, &src.name()), data)?;
            }
            if self.target.mode == Mode::Prism {
                let mmc = json!({"formatVersion":1,"components":[
                    {"uid":"net.minecraft","version":MC,"important":true},
                    {"uid":"net.fabricmc.intermediary","version":MC,"dependencyOnly":true},
                    {"uid":"net.fabricmc.fabric-loader","version":LOADER}]});
                tx.new_file(
                    &join(&self.dest, "mmc-pack.json"),
                    mmc.to_string().as_bytes(),
                )?;
                tx.new_file(
                    &join(&self.dest, "instance.cfg"),
                    format!("[General]\nInstanceType=OneSix\nname={}\n", self.name).as_bytes(),
                )?;
            }
            Ok(())
        })();
        if let Err(e) = result {
            tx.rollback()?;
            return Err(e);
        }
        Ok(backup)
    }
}

struct Transaction<'a> {
    root: &'a str,
    created: Vec<String>,
    moved: Vec<(String, String)>,
}
impl Transaction<'_> {
    fn mkdir(&mut self, path: &str) -> Result<()> {
        fs::create_directory(self.root, path).map_err(reason)?;
        self.created.push(path.into());
        Ok(())
    }
    fn ensure(&mut self, path: &str) -> Result<()> {
        let mut current = String::new();
        for part in path.split('/').filter(|p| !p.is_empty()) {
            current = join(&current, part);
            if !dir(self.root, &current) {
                self.mkdir(&current)?;
            }
        }
        Ok(())
    }
    fn new_file(&mut self, path: &str, bytes: &[u8]) -> Result<()> {
        vacant(self.root, path)?;
        let h = fs::begin_write(self.root, path).map_err(reason)?;
        let result = (|| {
            for chunk in bytes.chunks(BLOCK) {
                fs::append(h, chunk).map_err(reason)?;
            }
            vacant(self.root, path)?;
            fs::finish(h).map_err(reason)
        })();
        if result.is_err() {
            let _ = fs::abort(h);
        } else {
            self.created.push(path.into());
        }
        result
    }
    fn rollback(&mut self) -> Result<()> {
        let mut failed = false;
        // Preserve nonempty backup directories until all displaced files are back.
        for p in self
            .created
            .iter()
            .rev()
            .filter(|p| !p.starts_with("rinko-backups"))
        {
            failed |= fs::remove(self.root, p).is_err();
        }
        for (src, dst) in self.moved.iter().rev() {
            failed |= vacant(self.root, src).is_err() || fs::rename(self.root, dst, src).is_err();
        }
        for p in self
            .created
            .iter()
            .rev()
            .filter(|p| p.starts_with("rinko-backups"))
        {
            let _ = fs::remove(self.root, p);
        }
        if failed { Err("restore") } else { Ok(()) }
    }
}

#[derive(Default)]
pub struct Installer {
    ticket: u32,
    root: String,
    targets: Vec<Target>,
    picking: bool,
    plan: Option<Plan>,
    status: Value,
    transfer: Option<Transfer>,
}
#[derive(Default)]
struct Transfer {
    feed: Feed,
    started: bool,
    files: Vec<Vec<u8>>,
    data: Vec<u8>,
    hash: Sha256,
    offset: usize,
}
impl Installer {
    pub fn handle(&mut self, op: Operation, catalog: &Feed) -> Result<Value> {
        if let Operation::Status { ticket } = op {
            if ticket != self.ticket || ticket == 0 {
                return Err("stale");
            }
            return Ok(self.status.clone());
        }
        if self.transfer.is_some() {
            return Err("installing");
        }
        match op {
            Operation::Roots => {
                let roots: Vec<_> = fs::roots()
                    .map_err(reason)?
                    .into_iter()
                    .filter(|r| r.modify && !r.unrestricted)
                    .map(|r| json!({"id":r.id,"name":r.label}))
                    .collect();
                Ok(json!({"roots":roots}))
            }
            Operation::Pick => {
                if !self.picking {
                    fs::request_directory(true).map_err(reason)?;
                    self.picking = true
                }
                Ok(json!({"pending":true}))
            }
            Operation::Selection => {
                let selected = fs::poll_directory();
                self.picking = matches!(selected, Ok(fs::Selection::Pending));
                match selected.map_err(reason)? {
                    fs::Selection::Pending => Ok(json!({"pending":true})),
                    fs::Selection::Cancelled => Ok(json!({"cancelled":true})),
                    fs::Selection::Granted(id) => Ok(json!({"root":id})),
                }
            }
            Operation::Targets { root } => {
                self.plan = None;
                self.targets = discover(&root)?;
                self.root = root;
                Ok(json!({"targets":self.targets.iter().map(Target::view).collect::<Vec<_>>()}))
            }
            Operation::Preview {
                root,
                target,
                id,
                name,
            } => {
                self.plan = None;
                if root != self.root {
                    return Err("stale");
                }
                let selected = self.targets.get(target).ok_or("stale")?.clone();
                self.plan = Some(Plan::new(root, selected, name, catalog.selected(id)?)?);
                self.ticket = self.ticket.wrapping_add(1).max(1);
                self.status = json!({"phase":"scan"});
                Ok(json!({"ticket":self.ticket}))
            }
            Operation::Confirm { ticket } => {
                if ticket != self.ticket || self.status["phase"] != "ready" {
                    return Err("stale");
                }
                let plan = self.plan.as_ref().ok_or("stale")?;
                plan.check()?;
                if plan.needed.is_empty() && plan.old.is_empty() {
                    return Err("stale");
                }
                self.transfer = Some(Transfer::default());
                self.status = json!({"phase":"loading","progress":0});
                Ok(json!({"ticket":ticket}))
            }
            Operation::Status { .. } => unreachable!(),
        }
    }
    pub fn tick(&mut self) {
        if let Err(error) = self.advance() {
            self.status = json!({"error":error});
            self.transfer = None;
            self.plan = None;
        }
    }
    fn advance(&mut self) -> Result<()> {
        let Some(plan) = self.plan.as_mut() else {
            return Ok(());
        };
        if self.status["phase"] == "scan" {
            if plan.scan_one()? {
                self.status = plan.preview()
            }
            return Ok(());
        }
        let Some(t) = self.transfer.as_mut() else {
            return Ok(());
        };
        let Some(file) = plan.needed.get(t.files.len()) else {
            let backup = plan.commit(&t.files)?;
            self.status = json!({"phase":"done","backupPath":backup,"path":plan.title,"archive":plan.target.pack(),
                "folder":plan.target.mode==Mode::Folder});
            self.transfer = None;
            self.plan = None;
            return Ok(());
        };
        if !t.started {
            t.feed.start_file(file)?;
            t.started = true;
        }
        if t.data.is_empty() {
            if let Some(data) = t.feed.file()? {
                t.data = data;
            }
            let progress = (100 * t.files.len()
                + 90 * t.feed.received().max(t.data.len()) / file.size)
                / plan.needed.len();
            self.status = json!({"phase":"loading","file":file.id,"progress":progress});
            if t.data.is_empty() {
                return Ok(());
            }
        }
        let end = (t.offset + BLOCK).min(t.data.len());
        t.hash.update(&t.data[t.offset..end]);
        t.offset = end;
        if t.offset == t.data.len() {
            if file.size != t.data.len()
                || format!("sha256:{:x}", std::mem::take(&mut t.hash).finalize()) != file.digest
            {
                return Err("bad-jar");
            }
            verify(file, &t.data)?;
            t.files.push(std::mem::take(&mut t.data));
            t.offset = 0;
            t.started = false;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn names_stay_local() {
        for s in [
            "../mods", ".", "..", "x/y", "file:one", "ab\\cd", " abc", "x\nkey", "hidden.",
        ] {
            assert!(!valid_name(s))
        }
        assert!(valid_name("Ринко 1.21.1"));
    }
    #[test]
    fn pack_versions() {
        for (mc, loader, ok) in [
            ("1.21.1", "0.16.7", true),
            ("1.21.1", "0.16.14", true),
            ("1.21.1", "0.16.6", false),
            ("1.21.4", "0.16.14", false),
        ] {
            assert_eq!(check_pack(&json!({"components":[{"uid":"net.minecraft","version":mc},{"uid":"net.fabricmc.fabric-loader","version":loader}]})).is_ok(),ok);
        }
    }
    #[test]
    fn check_mod_and_dependency_id() {
        let file = Source {
            id: "rinko",
            version: "1".into(),
            url: "".into(),
            size: 0,
            digest: "".into(),
        };
        for (id, dep, ok) in [
            ("rinko", "byakushiki", true),
            ("other", "byakushiki", false),
            ("rinko", "tungstenbot", false),
        ] {
            let mut z = ZipWriter::new(Cursor::new(Vec::new()));
            z.start_file("fabric.mod.json", SimpleFileOptions::default())
                .unwrap();
            z.write_all(
                json!({"id":id,"version":"1","depends":{(dep):"*","minecraft":"1.21.1"}})
                    .to_string()
                    .as_bytes(),
            )
            .unwrap();
            assert_eq!(verify(&file, &z.finish().unwrap().into_inner()).is_ok(), ok)
        }
    }
}
