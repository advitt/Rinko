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
        #[serde(default)]
        direct: bool,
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
        vec![rinko, Self{id:"byakushiki",version:"0.2.6".into(),size:4098504,
            url:"https://github.com/advitt/Byakushiki/releases/download/v0.2.6/byakushiki-0.2.6.jar".into(),
            digest:"sha256:95ceaf7afcc0e4d925ee4f15667590f59d699659cca98344e5111b111231d955".into()},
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
    launcher: &'static str,
    marker: Option<&'static str>,
    official: Option<Official>,
    compatible: bool,
}
impl Target {
    fn pack(&self) -> bool {
        matches!(self.mode, Mode::Modrinth | Mode::Curse)
    }
    fn view(&self) -> Value {
        json!({"title":self.title,"mode":self.mode,"create":self.mode!=Mode::Existing,
            "archive":self.pack(),"launcher":self.launcher,"compatible":self.compatible,"path":self.path})
    }
}

// Only inspect fixed filenames inside the host grant. Profile paths (including
// Minecraft Launcher's absolute gameDir) are never used as file authority.
const PROFILES: [(&str, &str); 4] = [
    ("mmc-pack.json", "prism"),
    ("minecraftinstance.json", "curse"),
    ("profile.json", "modrinth"),
    ("instance.json", "at"),
];
fn marker(root: &str, base: &str) -> Option<(&'static str, &'static str)> {
    PROFILES
        .into_iter()
        .find(|(file, _)| fs::metadata(root, &join(base, file)).is_ok())
}
fn profile_bytes(root: &str, path: &str) -> Result<Vec<u8>> {
    let size = fs::metadata(root, path).map_err(reason)?.size;
    if size == 0 || size > 2 * 1024 * 1024 {
        return Err("incompatible");
    }
    let mut bytes = Vec::with_capacity(size as usize);
    while (bytes.len() as u64) < size {
        let chunk = fs::read_at(
            root,
            path,
            bytes.len() as u64,
            (size - bytes.len() as u64).min(BLOCK as u64) as u32,
        )
        .map_err(reason)?;
        if chunk.is_empty() {
            return Err("changed");
        }
        bytes.extend(chunk);
    }
    Ok(bytes)
}
fn display_name(name: &str) -> Option<String> {
    let text = name.trim();
    (!text.is_empty() && !text.chars().any(char::is_control))
        .then(|| text.chars().take(96).collect())
}
fn profile_title(launcher: &str, doc: &Value) -> Option<String> {
    let title = if launcher == "at" {
        &doc["launcher"]["name"]
    } else {
        &doc["name"]
    };
    title.as_str().and_then(display_name)
}
fn check_profile(launcher: &str, doc: &Value) -> Result<()> {
    let text = |key: &str| doc[key].as_str();
    let (mc, loader) = match launcher {
        "prism" => return check_pack(doc),
        "modrinth" => {
            if text("loader").is_some_and(|s| !s.eq_ignore_ascii_case("fabric")) {
                return Err("incompatible");
            }
            (text("game_version"), text("loader_version"))
        }
        "curse" => {
            let base = &doc["baseModLoader"];
            let name = base["name"].as_str().unwrap_or("");
            let fabric = name
                .split('-')
                .next()
                .is_some_and(|s| s.eq_ignore_ascii_case("fabric"));
            if !base.is_null() && base["type"] != 4 && !fabric {
                return Err("incompatible");
            }
            (
                text("gameVersion").or(base["minecraftVersion"].as_str()),
                base["forgeVersion"]
                    .as_str()
                    .or_else(|| name.split('-').nth(1)),
            )
        }
        "at" => {
            let loader = doc["libraries"].as_array().and_then(|libs| {
                libs.iter().find_map(|l| {
                    l["name"]
                        .as_str()?
                        .strip_prefix("net.fabricmc:fabric-loader:")
                })
            });
            if doc["libraries"].is_array() && loader.is_none() {
                return Err("incompatible");
            }
            (text("inheritsFrom").or(text("id")), loader)
        }
        _ => return Ok(()),
    };
    if mc.is_some_and(|v| v != MC) || loader.is_some_and(|v| !valid_loader(v)) {
        return Err("incompatible");
    }
    Ok(())
}
// Named Minecraft Launcher installations often share .minecraft/mods. Never
// resolve gameDir against the machine: custom locations need their own grant.
const LAUNCH_FILES: [&str; 2] = [
    "launcher_profiles.json",
    "launcher_profiles_microsoft_store.json",
];
#[derive(Clone)]
struct Official {
    file: &'static str,
    key: String,
    version: String,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Installation {
    name: Option<String>,
    last_version_id: Option<String>,
    game_dir: Option<String>,
}
fn official_profiles(bytes: &[u8]) -> Vec<(String, String, String)> {
    #[derive(Deserialize)]
    struct Config {
        profiles: std::collections::BTreeMap<String, Installation>,
    }
    let Ok(doc) = serde_json::from_slice::<Config>(bytes) else {
        return vec![];
    };
    doc.profiles
        .into_iter()
        .filter_map(|(key, item)| {
            if item.game_dir.is_some_and(|path| !path.trim().is_empty()) {
                return None;
            }
            let version = item.last_version_id?;
            if !version.starts_with("fabric-loader-") {
                return None;
            }
            let name = display_name(item.name.as_deref().unwrap_or(""))
                .or_else(|| display_name(&version))?;
            Some((key, name, version))
        })
        .collect()
}
fn official_compatible(version: &str) -> bool {
    version
        .strip_prefix("fabric-loader-")
        .and_then(|s| s.split_once('-'))
        .is_some_and(|(loader, mc)| mc == MC && valid_loader(loader))
}
fn shared_profiles(root: &str, base: &str) -> Vec<Target> {
    let mut items = vec![];
    for file in LAUNCH_FILES {
        let Ok(data) = profile_bytes(root, &join(base, file)) else {
            continue;
        };
        for (key, name, version) in official_profiles(&data) {
            items.push(Target {
                title: format!("{name} · .minecraft/mods"),
                path: join(base, "mods"),
                mode: Mode::Existing,
                instance: base.into(),
                launcher: "minecraft",
                marker: None,
                compatible: official_compatible(&version),
                official: Some(Official { file, key, version }),
            });
        }
    }
    items
}
fn inspect(
    root: &str,
    base: &str,
    hint: &'static str,
    source: Option<(&'static str, &'static str)>,
) -> (&'static str, Option<String>, Result<()>) {
    let Some((file, launcher)) = source else {
        return (hint, None, Ok(()));
    };
    let parsed = profile_bytes(root, &join(base, file))
        .and_then(|b| serde_json::from_slice::<Value>(&b).map_err(|_| "incompatible"));
    let doc = match parsed {
        Ok(doc) if doc.is_object() => doc,
        _ => return (launcher, None, Err("incompatible")),
    };
    let name = if launcher == "prism" {
        profile_bytes(root, &join(base, "instance.cfg"))
            .ok()
            .and_then(|cfg| {
                String::from_utf8_lossy(&cfg)
                    .lines()
                    .find_map(|line| display_name(line.strip_prefix("name=")?))
            })
    } else {
        profile_title(launcher, &doc)
    };
    (launcher, name, check_profile(launcher, &doc))
}
fn check_instance(root: &str, target: &Target) -> Result<()> {
    if !target.compatible {
        return Err("incompatible");
    }
    if let Some(install) = &target.official {
        let data = profile_bytes(root, &join(&target.instance, install.file))?;
        if !official_profiles(&data)
            .into_iter()
            .any(|(key, _, version)| key == install.key && version == install.version)
        {
            return Err("changed");
        }
    }
    let source = marker(root, &target.instance);
    if source.map(|p| p.0) != target.marker {
        return Err("changed");
    }
    let (launcher, _, status) = inspect(root, &target.instance, "", source);
    status?;
    if !launcher.is_empty() && launcher != target.launcher {
        return Err("changed");
    }
    Ok(())
}

// The quick installer receives one directory from the system picker. A
// launcher's whole library is never an implicit selection of one child.
fn selected_mods(
    label: &str,
    profile: Option<&str>,
    recognized: bool,
    is_dir: impl Fn(&str) -> bool,
) -> Result<&'static str> {
    if label.eq_ignore_ascii_case("mods") {
        return Ok("");
    }
    let mut paths = ["mods", ".minecraft/mods", "minecraft/mods", "instance/mods"]
        .into_iter()
        .filter(|path| is_dir(path));
    if let Some(path) = paths.next() {
        return if paths.next().is_some() {
            Err("choose-instance")
        } else {
            Ok(path)
        };
    }
    let mut nested = [
        (".minecraft", ".minecraft/mods"),
        ("minecraft", "minecraft/mods"),
        ("instance", "instance/mods"),
    ]
    .into_iter()
    .filter(|(base, _)| is_dir(base) && !is_dir(&join(base, "Instances")));
    if let Some((_, path)) = nested.next() {
        return if nested.next().is_some() {
            Err("choose-instance")
        } else {
            Ok(path)
        };
    }
    if profile == Some("prism") {
        return Ok(".minecraft/mods");
    }
    if profile.is_some()
        || recognized
        || is_dir("saves")
        || label.eq_ignore_ascii_case(".minecraft")
        || (label.eq_ignore_ascii_case("minecraft") && !is_dir("Instances"))
    {
        return Ok("mods");
    }
    Err("choose-instance")
}

fn discover(root: &str, direct: bool) -> Result<Vec<Target>> {
    let label = root_label(root)?;
    let mut result = Vec::new();
    let mut add = |title: String, path: String, instance: String, hint: &'static str| {
        if !result.iter().any(|t: &Target| t.path == path) {
            let source = marker(root, &instance);
            if source.is_none() && hint == "minecraft" {
                let named = shared_profiles(root, &instance);
                if !named.is_empty() {
                    result.extend(named);
                    return;
                }
            }
            let (launcher, name, status) = inspect(root, &instance, hint, source);
            result.push(Target {
                title: name.unwrap_or(title),
                path,
                marker: source.map(|p| p.0),
                official: None,
                instance,
                launcher,
                compatible: status.is_ok(),
                mode: Mode::Existing,
            });
        }
    };
    if direct {
        let profile = marker(root, "");
        let path = selected_mods(
            &label,
            profile.map(|(_, kind)| kind),
            fs::metadata(root, "options.txt").is_ok()
                || LAUNCH_FILES
                    .iter()
                    .any(|name| fs::metadata(root, name).is_ok()),
            |path| dir(root, path),
        )?;
        let base = path.strip_suffix("/mods").unwrap_or("");
        let instance = if profile.is_some() { "" } else { base };
        let official = !path.is_empty()
            && LAUNCH_FILES
                .iter()
                .any(|name| fs::metadata(root, &join(instance, name)).is_ok());
        add(
            label,
            path.into(),
            instance.into(),
            if official { "minecraft" } else { "" },
        );
        // Multiple official profiles can point to the same physical mods folder.
        // Prefer a matching Fabric profile, preserving its validation at commit.
        result.sort_by_key(|target| !target.compatible);
        result.truncate(1);
        return Ok(result);
    }
    if label.eq_ignore_ascii_case("mods") {
        add(label, "".into(), "".into(), "");
        return Ok(result);
    }
    let game = |base: &str| {
        [".minecraft", "minecraft", "instance"]
            .into_iter()
            .map(|s| join(base, s))
            .find(|s| dir(root, s) && !dir(root, &join(s, "Instances")))
    };
    let container = ["instances", "profiles", "installations"]
        .iter()
        .any(|n| label.eq_ignore_ascii_case(n));
    let mut parents = vec![];
    for base in [
        "instances",
        "Instances",
        "profiles",
        "Profiles",
        "installations",
        "minecraft/Instances",
    ] {
        if dir(root, base) && !parents.iter().any(|n: &&str| n.eq_ignore_ascii_case(base)) {
            parents.push(base);
        }
    }
    let lower = label.to_ascii_lowercase();
    let hint = if lower.contains("gdlauncher") {
        "gd"
    } else if lower == ".ftba" || lower == "ftb" {
        "ftb"
    } else if lower.contains("curseforge") {
        "curse"
    } else if lower.contains("atlauncher") {
        "at"
    } else if lower.contains("modrinth") || lower == "profiles" {
        "modrinth"
    } else if lower.contains("prism") || lower.contains("multimc") {
        "prism"
    } else if lower.contains("tlegacy") || fs::metadata(root, "legacy.properties").is_ok() {
        "legacy"
    } else if lower == ".minecraft" || LAUNCH_FILES.iter().any(|f| fs::metadata(root, f).is_ok()) {
        "minecraft"
    } else {
        ""
    };
    let profile = marker(root, "");
    let direct = dir(root, "mods")
        || hint == "minecraft"
        || lower == ".minecraft"
        || (lower == "minecraft" && parents.is_empty())
        || dir(root, "saves")
        || profile.is_some_and(|(_, kind)| kind != "prism");
    let sub = game("");
    if let Some(sub) = &sub {
        let kind = if hint.is_empty() && sub == "instance" {
            "nested"
        } else if hint.is_empty()
            && sub == ".minecraft"
            && LAUNCH_FILES
                .iter()
                .any(|f| fs::metadata(root, &join(sub, f)).is_ok())
        {
            "minecraft"
        } else {
            hint
        };
        let base = if kind == "minecraft" {
            sub.as_str()
        } else {
            ""
        };
        add(label.clone(), join(sub, "mods"), base.into(), kind);
    } else if profile.is_some_and(|(_, kind)| kind == "prism") {
        add(label.clone(), ".minecraft/mods".into(), "".into(), "prism");
    } else if direct {
        add(label.clone(), "mods".into(), "".into(), hint);
    }
    if container || (parents.is_empty() && !direct && sub.is_none() && profile.is_none()) {
        parents.push("")
    }
    for base in &parents {
        let children = entries(root, base)?;
        if children.len() > 512 {
            return Err("too-many");
        }
        let kind = if base.eq_ignore_ascii_case("profiles") {
            "modrinth"
        } else if *base == "minecraft/Instances" {
            "curse"
        } else {
            hint
        };
        for child in children {
            let path = join(base, &child);
            if !dir(root, &path) || child == "rinko-backups" {
                continue;
            }
            if let Some(sub) = game(&path) {
                let kind = if kind.is_empty() {
                    if sub.ends_with("/instance") {
                        "nested"
                    } else {
                        "prism"
                    }
                } else {
                    kind
                };
                add(child, join(&sub, "mods"), path, kind);
            } else if dir(root, &join(&path, "mods"))
                || dir(root, &join(&path, "saves"))
                || marker(root, &path).is_some()
            {
                let mods = if fs::metadata(root, &join(&path, "mmc-pack.json")).is_ok() {
                    ".minecraft/mods"
                } else {
                    "mods"
                };
                add(child, join(&path, mods), path, kind);
            }
        }
    }
    if !container && parents.iter().all(|n| n.is_empty()) && result.is_empty() {
        result.push(Target {
            title: format!("{label} / mods"),
            path: "mods".into(),
            instance: "".into(),
            launcher: hint,
            marker: None,
            official: None,
            compatible: true,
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
    let hint = if result.is_empty() && hint.is_empty() && (lower == "instances" || !base.is_empty())
    {
        "prism"
    } else {
        hint
    };
    for mode in [Mode::Prism, Mode::Folder, Mode::Modrinth, Mode::Curse] {
        result.push(Target {
            title: String::new(),
            path: base.into(),
            mode,
            instance: "".into(),
            launcher: hint,
            marker: None,
            official: None,
            compatible: true,
        });
    }
    Ok(result)
}

fn valid_loader(loader: &str) -> bool {
    let Ok(nums) = loader
        .split('.')
        .map(str::parse::<u32>)
        .collect::<std::result::Result<Vec<_>, _>>()
    else {
        return false;
    };
    nums.len() == 3 && nums.as_slice() >= &[0u32, 16, 7][..]
}
fn check_pack(info: &Value) -> Result<()> {
    let rows = info["components"].as_array().ok_or("incompatible")?;
    let ver = |id: &str| {
        rows.iter()
            .find(|r| r["uid"] == id)
            .and_then(|v| v["version"].as_str())
    };
    let loader = ver("net.fabricmc.fabric-loader").ok_or("incompatible")?;
    if ver("net.minecraft") != Some(MC) || !valid_loader(loader) {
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
            check_instance(&root, &target)?;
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
        check_instance(&self.root, &self.target)?;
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
    targets: std::collections::BTreeMap<String, Vec<Target>>,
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
                self.targets.clear();
                self.plan = None;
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
            Operation::Targets { root, direct } => {
                self.plan = None;
                self.targets.remove(&root);
                let rows = discover(&root, direct)?;
                let view = json!({"targets":rows.iter().map(Target::view).collect::<Vec<_>>()});
                self.targets.insert(root, rows);
                Ok(view)
            }
            Operation::Preview {
                root,
                target,
                id,
                name,
            } => {
                self.plan = None;
                let selected = self
                    .targets
                    .get(&root)
                    .and_then(|rows| rows.get(target))
                    .ok_or("stale")?
                    .clone();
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
    fn selected_folder_is_the_only_target() {
        let pick =
            |name: &str, dirs: &[&str]| selected_mods(name, None, false, |p| dirs.contains(&p));
        assert_eq!(pick("mods", &[]), Ok(""));
        assert_eq!(pick("Rinko", &["mods"]), Ok("mods"));
        assert_eq!(
            pick("Rinko", &["minecraft", "minecraft/mods"]),
            Ok("minecraft/mods")
        );
        assert_eq!(pick("Rinko", &[".minecraft"]), Ok(".minecraft/mods"));
        assert_eq!(pick("Rinko", &["instance/mods"]), Ok("instance/mods"));
        assert_eq!(pick("minecraft", &[]), Ok("mods"));
        assert_eq!(
            selected_mods("Fresh", Some("prism"), false, |_| false),
            Ok(".minecraft/mods")
        );
        assert_eq!(
            pick("instances", &["A/mods", "B/mods"]),
            Err("choose-instance")
        );
        assert_eq!(pick("Downloads", &[]), Err("choose-instance"));
        assert_eq!(
            pick("A", &["mods", ".minecraft/mods"]),
            Err("choose-instance")
        );
        assert_eq!(
            pick("CurseForge", &["minecraft", "minecraft/Instances"]),
            Err("choose-instance")
        );
    }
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
    fn shared_minecraft_profiles() {
        let data = json!({"profiles":{
            "classic":{"name":"Ринко", "lastVersionId":"fabric-loader-0.16.7-1.21.1"},
            "outside":{"name":"Other game","gameDir":"C:/Other Game","lastVersionId":"fabric-loader-0.16.7-1.21.1"},
            "normal":{"lastVersionId":"latest-release"}
        }});
        let rows = official_profiles(&serde_json::to_vec(&data).unwrap());
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].1, "Ринко");
        assert!(official_compatible(&rows[0].2));
        assert!(!official_compatible("fabric-loader-0.16.6-1.21.1"));
        assert!(!official_compatible("fabric-loader-0.16.10-1.21.5"));
    }
    #[test]
    fn launcher_metadata() {
        let m = json!({"name":"Поляна","game_version":"1.21.1","loader":"fabric","loader_version":"0.16.14"});
        assert_eq!(profile_title("modrinth", &m).as_deref(), Some("Поляна"));
        assert!(check_profile("modrinth", &m).is_ok());
        assert!(check_profile("modrinth", &json!({"loader":"quilt"})).is_err());
        assert!(check_profile("modrinth", &json!({"game_version":"1.21.4"})).is_err());
        assert!(
            check_profile(
                "curse",
                &json!({"gameVersion":"1.21.1","baseModLoader":{"name":"fabric-0.16.9-1.21.1"}})
            )
            .is_ok()
        );
        assert!(check_profile("curse", &json!({"baseModLoader":{"name":"forge-55"}})).is_err());
        let at = json!({"launcher":{"name":"AT world"},"inheritsFrom":"1.21.1","libraries":[{"name":"net.fabricmc:fabric-loader:0.16.7"}]});
        assert_eq!(profile_title("at", &at).as_deref(), Some("AT world"));
        assert!(check_profile("at", &at).is_ok());
        assert!(check_profile("at", &json!({"libraries":[]})).is_err());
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
