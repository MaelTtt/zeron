use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::Duration;

use anyhow::{Context, bail, ensure};
use serde::{Deserialize, Serialize};

pub const FILE: &str = "selfhost.json";

/// A self-hosted edge and the workspace token it accepts. Kept in one file in
/// the data dir so the service, the CLI and the desktop app can't disagree.
#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Link {
    pub edge: String,
    pub token: String,
}

impl std::fmt::Debug for Link {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Link")
            .field("edge", &self.edge)
            .field("token", &"<redacted>")
            .finish()
    }
}

impl Link {
    pub fn new(edge: &str, token: &str) -> anyhow::Result<Self> {
        let url = reqwest::Url::parse(edge.trim()).context("the server address isn't a URL")?;
        ensure!(
            matches!(url.scheme(), "http" | "https") && url.host_str().is_some(),
            "the server address must start with http:// or https://"
        );
        ensure!(
            url.username().is_empty()
                && url.password().is_none()
                && url.query().is_none()
                && url.fragment().is_none()
                && url.path() == "/",
            "the server address must be just a scheme, host and port"
        );
        let token = token.trim();
        ensure!(
            token
                .split_once('@')
                .is_some_and(|(user, org)| !user.is_empty() && !org.is_empty())
                && token.chars().all(|c| c.is_ascii_graphic()),
            "the token must look like <secret>@<workspace>"
        );
        Ok(Self {
            edge: url.as_str().trim_end_matches('/').to_owned(),
            token: token.to_owned(),
        })
    }

    pub fn from_url(text: &str) -> anyhow::Result<Self> {
        let url = reqwest::Url::parse(text.trim()).context("not a Zeron link")?;
        ensure!(
            url.scheme() == "zeron" && url.host_str() == Some("link"),
            "not a Zeron link (zeron://link?…)"
        );
        let param = |name: &str| {
            url.query_pairs()
                .find(|(key, _)| key == name)
                .map(|(_, value)| value.into_owned())
                .with_context(|| format!("the link has no {name}"))
        };
        Self::new(&param("edge")?, &param("token")?)
    }

    pub fn to_url(&self) -> String {
        let mut url = reqwest::Url::parse("zeron://link").expect("static URL");
        url.query_pairs_mut()
            .append_pair("edge", &self.edge)
            .append_pair("token", &self.token);
        url.into()
    }
}

pub fn path(data_dir: &Path) -> PathBuf {
    data_dir.join(FILE)
}

pub fn read(data_dir: &Path) -> anyhow::Result<Option<Link>> {
    let path = path(data_dir);
    let raw = match std::fs::read_to_string(&path) {
        Ok(raw) => raw,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(error) => return Err(error).with_context(|| format!("reading {}", path.display())),
    };
    let link: Link =
        serde_json::from_str(&raw).with_context(|| format!("{} is damaged", path.display()))?;
    Link::new(&link.edge, &link.token).map(Some)
}

pub fn load(data_dir: &Path) -> Option<Link> {
    read(data_dir).unwrap_or_else(|error| {
        eprintln!("zeron: ignoring the self-hosted link: {error:#}");
        None
    })
}

fn save(data_dir: &Path, link: &Link) -> anyhow::Result<()> {
    use std::io::Write as _;
    std::fs::create_dir_all(data_dir)?;
    let path = path(data_dir);
    let staged = path.with_extension("json.new");
    let _ = std::fs::remove_file(&staged);
    let mut options = std::fs::OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(&mut options, 0o600);
    let mut file = options.open(&staged)?;
    file.write_all(&serde_json::to_vec_pretty(link)?)?;
    file.sync_all()?;
    std::fs::rename(&staged, &path).with_context(|| format!("writing {}", path.display()))
}

fn is_ssh_target(text: &str) -> bool {
    !text.starts_with('-')
        && !text.contains("://")
        && !text.is_empty()
        && text
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '@' | '.' | '-' | '_' | ':'))
}

fn fetch_over_ssh(target: &str, prompts: bool) -> anyhow::Result<Link> {
    let batch = if prompts { "BatchMode=no" } else { "BatchMode=yes" };
    let output = Command::new("ssh")
        .args(["-o", "ConnectTimeout=10", "-o", batch, "--", target, "cat .zeron/selfhost.json"])
        .stdin(if prompts { Stdio::inherit() } else { Stdio::null() })
        .stderr(Stdio::inherit())
        .output()
        .context("running ssh")?;
    ensure!(
        output.status.success(),
        "couldn't read ~/.zeron/selfhost.json on {target}: is it reachable, and is the server set up there (selfhost/install.sh)?"
    );
    let link: Link = serde_json::from_slice(&output.stdout)
        .with_context(|| format!("{target} didn't answer with a link"))?;
    Link::new(&link.edge, &link.token)
}

async fn check(link: &Link) -> anyhow::Result<()> {
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(10))
        .redirect(reqwest::redirect::Policy::none())
        .build()?;
    let answer = client
        .get(format!("{}/plugin-keys", link.edge))
        .bearer_auth(&link.token)
        .send()
        .await
        .with_context(|| format!("can't reach {}: is this device on the tailnet?", link.edge))?;
    match answer.status().as_u16() {
        200 => Ok(()),
        401 | 403 => bail!("{} refused the token", link.edge),
        status => bail!("{} answered {status}; is it a Zeron server?", link.edge),
    }
}

/// Reads, checks and keeps a link. `prompts`: whether SSH may ask for a
/// password or a host key, which only a terminal can answer.
pub async fn link_to(data_dir: &Path, source: &str, prompts: bool) -> anyhow::Result<Link> {
    let source = source.trim();
    let link = if source.starts_with("zeron://") {
        Link::from_url(source)?
    } else if is_ssh_target(source) {
        fetch_over_ssh(source, prompts)?
    } else {
        bail!("give an SSH target (user@host) or a zeron://link?… address");
    };
    check(&link).await?;
    save(data_dir, &link)?;
    retire_env(data_dir)?;
    Ok(link)
}

const RETIRED: &[&str] = &[
    "ZERON_EDGE_URL",
    "ZERON_EDGE_TOKEN",
    "ZERON_WORKOS_CLIENT_ID",
    "ZERON_RELEASES_URL",
];

/// The service reads `env` beside the link, and variables win over it: drop
/// what an earlier hand-made setup left there. Everything else stays.
fn retire_env(data_dir: &Path) -> anyhow::Result<()> {
    let path = data_dir.join("env");
    let Ok(text) = std::fs::read_to_string(&path) else {
        return Ok(());
    };
    let kept: String = text
        .split_inclusive('\n')
        .filter(|line| {
            let line = line.trim_start();
            let line = line.strip_prefix("export ").unwrap_or(line);
            !line.starts_with("# zeron-connect")
                && !line.split_once('=').is_some_and(|(key, _)| RETIRED.contains(&key.trim()))
        })
        .collect();
    if kept != text {
        std::fs::write(&path, kept).with_context(|| format!("writing {}", path.display()))?;
    }
    Ok(())
}

/// Whether there was a link to forget.
pub fn forget(data_dir: &Path) -> std::io::Result<bool> {
    match std::fs::remove_file(path(data_dir)) {
        Ok(()) => Ok(true),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(false),
        Err(error) => Err(error),
    }
}

pub async fn link(data_dir: &Path, source: &str) -> anyhow::Result<()> {
    let link = link_to(data_dir, source, true).await?;
    println!("Linked to {}.", link.edge);
    for name in ["ZERON_EDGE_URL", "ZERON_EDGE_TOKEN", "ZERON_WORKOS_CLIENT_ID"] {
        if std::env::var_os(name).is_some() {
            println!("Note: {name} is set in this environment and wins over the link; unset it.");
        }
    }
    restart_service();
    Ok(())
}

pub fn unlink(data_dir: &Path) -> anyhow::Result<()> {
    if !forget(data_dir)? {
        println!("Not linked.");
        return Ok(());
    }
    println!("Unlinked. Synced chats stay on this device and come back if you link again.");
    restart_service();
    Ok(())
}

fn restart_service() {
    if crate::daemon::restart_if_running() {
        println!("Restarted the background service.");
    }
    println!("If the Zeron app is open, quit and reopen it.");
}

pub fn pair(data_dir: &Path, url_only: bool) -> anyhow::Result<()> {
    let link = read(data_dir)?.context("this device isn't linked to a self-hosted server")?;
    let url = link.to_url();
    if url_only {
        println!("{url}");
        return Ok(());
    }
    let code = qrcode::QrCode::new(url.as_bytes())?;
    println!(
        "{}",
        code.render::<qrcode::render::unicode::Dense1x2>()
            .dark_color(qrcode::render::unicode::Dense1x2::Light)
            .light_color(qrcode::render::unicode::Dense1x2::Dark)
            .build()
    );
    println!("Scan it with the phone's camera, or paste this in the app:\n\n{url}\n");
    println!("It holds your workspace token: anyone with it can read and drive every chat.");
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_link_survives_its_url() {
        let link = Link::new("http://100.64.0.3:27640/", "me-a1+b&c@home").unwrap();
        assert_eq!(link.edge, "http://100.64.0.3:27640");
        assert_eq!(Link::from_url(&link.to_url()).unwrap(), link);
    }

    #[test]
    fn bad_links_are_refused() {
        for (edge, token) in [
            ("ftp://host", "a@b"),
            ("http://user:pw@host", "a@b"),
            ("http://host/path", "a@b"),
            ("http://host", "no-workspace"),
            ("http://host", "@home"),
            ("http://host", "a@b\nc"),
        ] {
            assert!(Link::new(edge, token).is_err(), "{edge} {token}");
        }
        assert!(Link::from_url("zeron://callback?edge=http://h&token=a@b").is_err());
    }

    #[test]
    fn ssh_targets_cannot_carry_options_or_commands() {
        for good in ["johnny@silverhand.ts.internal", "silverhand", "me@100.64.0.3"] {
            assert!(is_ssh_target(good), "{good}");
        }
        for bad in ["-oProxyCommand=x", "a b", "host;ls", "$(x)", "http://h", ""] {
            assert!(!is_ssh_target(bad), "{bad}");
        }
    }

    #[test]
    fn linking_retires_the_variables_it_replaces() {
        let dir = tempfile::tempdir().unwrap();
        let env = dir.path().join("env");
        std::fs::write(
            &env,
            "LD_LIBRARY_PATH=/lib\n# zeron-connect: x\nexport ZERON_EDGE_URL=http://h\nZERON_EDGE_TOKEN=a@b\nZERON_WORKOS_CLIENT_ID=\nZERON_RELEASES_URL=https://zeron.sh/releases\nZERON_AUTO_UPDATE=1\n",
        )
        .unwrap();
        retire_env(dir.path()).unwrap();
        assert_eq!(std::fs::read_to_string(&env).unwrap(), "LD_LIBRARY_PATH=/lib\nZERON_AUTO_UPDATE=1\n");
    }

    #[test]
    fn the_file_is_private_and_debug_hides_the_token() {
        let dir = tempfile::tempdir().unwrap();
        assert_eq!(read(dir.path()).unwrap(), None);
        let link = Link::new("http://h:1", "secret@home").unwrap();
        save(dir.path(), &link).unwrap();
        save(dir.path(), &link).unwrap();
        assert_eq!(read(dir.path()).unwrap(), Some(link.clone()));
        assert!(!format!("{link:?}").contains("secret"));
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt as _;
            let mode = std::fs::metadata(path(dir.path())).unwrap().permissions().mode();
            assert_eq!(mode & 0o777, 0o600);
        }
    }
}
