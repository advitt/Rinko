//! Public Rinko releases. All outbound endpoints are selected by the backend.
//! A world query can expire before GitHub answers, so the panel polls a ticket.
use super::{http_error, http_request as http};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
type Result<T> = std::result::Result<T, &'static str>;
const API: &str = "https://api.github.com/repos/advitt/Rinko/releases";
const LIMIT: usize = 12 * 1024 * 1024;
const CHUNK: usize = 16 * 1024;

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "lowercase", deny_unknown_fields)]
pub enum Operation {
    List,
    Jar { id: u64 },
    Poll { ticket: u32, offset: usize },
}
#[derive(Deserialize)]
struct Release {
    tag_name: String,
    target_commitish: String,
    draft: bool,
    prerelease: bool,
    assets: Vec<Asset>,
}
#[derive(Deserialize)]
struct Asset {
    id: u64,
    state: String,
    name: String,
    size: usize,
    digest: Option<String>,
}
#[derive(Serialize)]
struct Offer {
    #[serde(skip)]
    download_url: String,
    version: String,
    channel: &'static str,
    id: u64,
    size: usize,
    digest: String,
}
fn offers(data: &[u8]) -> Result<Vec<Offer>> {
    let rows: Vec<Release> = serde_json::from_slice(data).map_err(|_| "invalid-response")?;
    let mut list = Vec::<Offer>::new();
    for row in rows {
        if row.draft {
            continue;
        }
        let branch = row.target_commitish.as_str();
        let channel = match branch {
            "dev" => "dev",
            "main" => "main",
            sha if sha.len() == 40 && sha.bytes().all(|b| b.is_ascii_hexdigit()) => {
                if row.prerelease { "dev" } else { "main" }
            }
            _ => continue,
        };
        let tag = row.tag_name.strip_prefix('v').unwrap_or(&row.tag_name);
        // hug.12 is the first release that depends on the new Byakushiki ID.
        if tag
            .strip_prefix("0.2.83-hug.")
            .and_then(|n| n.parse::<u32>().ok())
            .is_some_and(|n| n < 12)
        {
            continue;
        }
        if tag.len() > 48
            || !tag.starts_with(|c: char| c.is_ascii_digit())
            || !tag
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b".+-".contains(&b))
        {
            continue;
        }
        let name = format!("rinko-{tag}.jar");
        for asset in row.assets {
            if asset.state != "uploaded"
                || asset.name != name
                || asset.size == 0
                || asset.size > LIMIT
                || asset.id == 0
                || asset.id > 9_007_199_254_740_991
                || list.iter().any(|x| x.version == tag)
            {
                continue;
            }
            let Some(digest) = asset.digest else { continue };
            if !digest.starts_with("sha256:")
                || digest.len() != 71
                || !digest[7..].bytes().all(|b| b.is_ascii_hexdigit())
            {
                continue;
            }
            // Use the public release link for the bytes, not a second API request.
            // Only the validated tag and exact asset name enter the URL.
            let download_url = format!(
                "https://github.com/advitt/Rinko/releases/download/{}/{}",
                row.tag_name, name
            );
            list.push(Offer {
                download_url,
                version: tag.into(),
                channel,
                id: asset.id,
                size: asset.size,
                digest: digest.to_lowercase(),
            });
        }
    }
    Ok(list)
}

#[derive(Default)]
pub struct Feed {
    entries: Vec<Offer>,
    ticket: u32,
    request: Option<u64>,
    size: Option<usize>,
    redirected: bool,
    ok: bool,
    data: Vec<u8>,
    failure: Option<&'static str>,
}
impl Drop for Feed {
    fn drop(&mut self) {
        self.close();
    }
}
impl Feed {
    fn close(&mut self) {
        if let Some(id) = self.request.take() {
            let _ = http::close(id);
        }
    }
    fn get(&mut self, url: String) -> Result<()> {
        let headers = vec![http::Header {
            name: "user-agent".into(),
            value: "Rinko-RTW".into(),
        }];
        let req = http::Request {
            method: "GET".into(),
            url,
            headers,
            body: vec![],
            max_response_bytes: self.size.unwrap_or(1024 * 1024).max(4096) as u32,
        };
        self.request = Some(http::start_with_timeout(&req, 45_000).map_err(http_error)?);
        Ok(())
    }
    pub fn handle(&mut self, op: Operation) -> Result<Value> {
        let (url, size) = match op {
            Operation::List => (format!("{API}?per_page=50"), None),
            Operation::Jar { id } => {
                let entry = self
                    .entries
                    .iter()
                    .find(|o| o.id == id)
                    .ok_or("refresh-releases")?;
                (entry.download_url.clone(), Some(entry.size))
            }
            Operation::Poll { ticket, offset } => {
                if ticket != self.ticket || ticket == 0 {
                    return Err("refresh-releases");
                }
                if let Some(reason) = self.failure {
                    return Err(reason);
                }
                if self.request.is_some() {
                    return Ok(json!({"pending":true,"received":self.data.len()}));
                }
                if self.size.is_none() {
                    return Ok(json!({"entries":self.entries}));
                }
                if offset >= self.data.len() {
                    return Err("invalid-offset");
                }
                let bytes = &self.data[offset..self.data.len().min(offset + CHUNK)];
                const HEX: &[u8] = b"0123456789abcdef";
                let mut text = String::with_capacity(bytes.len() * 2);
                for b in bytes {
                    text.push(HEX[(b >> 4) as usize] as char);
                    text.push(HEX[(b & 15) as usize] as char);
                }
                return Ok(json!({"chunk":text}));
            }
        };
        self.close();
        self.data.clear();
        self.size = size;
        self.ok = false;
        self.failure = None;
        self.redirected = false;
        self.ticket = self.ticket.wrapping_add(1).max(1);
        self.get(url)?;
        Ok(json!({"ticket":self.ticket}))
    }
    pub fn tick(&mut self) {
        if let Err(reason) = self.pump() {
            self.close();
            self.data.clear();
            self.failure = Some(reason);
        }
    }
    fn pump(&mut self) -> Result<()> {
        let Some(id) = self.request else {
            return Ok(());
        };
        for _ in 0..8 {
            match http::poll(id, CHUNK as u32).map_err(http_error)? {
                http::Event::Pending => break,
                http::Event::Failed(e) => return Err(http_error(e)),
                http::Event::Response(head)
                    if head.status == 302 && self.size.is_some() && !self.redirected =>
                {
                    let loc = head
                        .headers
                        .into_iter()
                        .find(|h| h.name.eq_ignore_ascii_case("location"))
                        .map(|h| h.value)
                        .filter(|s| {
                            s.starts_with("https://release-assets.githubusercontent.com/")
                                && s.len() <= 8192
                        })
                        .ok_or("release-redirect")?;
                    self.close();
                    self.redirected = true;
                    return self.get(loc);
                }
                http::Event::Response(head) => match head.status {
                    200 => self.ok = true,
                    403 | 429 => return Err("release-limit"),
                    _ => return Err("unreachable"),
                },
                http::Event::Data(bytes) => {
                    if !self.ok || self.data.len() + bytes.len() > self.size.unwrap_or(1024 * 1024)
                    {
                        return Err("invalid-response");
                    }
                    self.data.extend(bytes);
                }
                http::Event::Completed => {
                    self.close();
                    if !self.ok || self.size.is_some_and(|size| size != self.data.len()) {
                        return Err("invalid-response");
                    }
                    if self.size.is_none() {
                        self.entries = offers(&self.data)?;
                        self.data.clear();
                    }
                    break;
                }
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn release(branch: &str, tag: &str) -> Value {
        json!({
            "tag_name": tag, "target_commitish": branch, "draft": false, "prerelease": true,
            "assets": [{
                "name": format!("rinko-{}.jar", tag.trim_start_matches('v')),
                "id": 1, "size": 128, "state": "uploaded",
                "digest": format!("sha256:{}", "ab".repeat(32)),
            }],
        })
    }

    #[test]
    fn both_branches_keep_order_and_collapse_duplicate_versions() {
        let dev = release("dev", "v0.2.83-hug.12");
        let main = release("main", "0.3.0");
        let legacy = release("dev", "v0.2.83-hug.11");
        let data = serde_json::to_vec(&[&legacy, &dev, &main, &dev]).unwrap();
        let rows = offers(&data).unwrap();
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].version, "0.2.83-hug.12");
        assert_eq!(rows[0].channel, "dev");
        assert_eq!(rows[1].version, "0.3.0");
        assert_eq!(rows[1].channel, "main");
        assert_eq!(
            rows[0].download_url,
            "https://github.com/advitt/Rinko/releases/download/v0.2.83-hug.12/rinko-0.2.83-hug.12.jar"
        );
        assert_eq!(
            rows[1].download_url,
            "https://github.com/advitt/Rinko/releases/download/0.3.0/rinko-0.3.0.jar"
        );
        assert!(json!(rows[0]).get("download_url").is_none());
    }

    #[test]
    fn commit_targets_use_the_publishers_prerelease_flag() {
        let mut row = release(&"a".repeat(40), "1.2.3");
        for (flag, channel) in [(true, "dev"), (false, "main")] {
            row["prerelease"] = json!(flag);
            assert_eq!(
                offers(json!([row]).to_string().as_bytes()).unwrap()[0].channel,
                channel
            );
        }
    }

    #[test]
    fn skip_incomplete_private_or_unrelated_releases() {
        for (key, value) in [
            ("/draft", json!(true)),
            ("/target_commitish", json!("experiment")),
            ("/assets/0/id", json!(0)),
            ("/assets/0/size", json!(LIMIT + 1)),
            ("/assets/0/name", json!("rinko-0.3.0-sources.jar")),
            ("/assets/0/digest", json!(null)),
            ("/assets/0/digest", json!("sha256:short")),
            ("/assets/0/state", json!("starter")),
        ] {
            let mut row = release("main", "v0.3.0");
            *row.pointer_mut(key).unwrap() = value;
            let data = serde_json::to_vec(&[row, release("main", "v1/2")]).unwrap();
            assert!(offers(&data).unwrap().is_empty(), "{key}");
        }
    }
}
