//! Usage that only the agent's own program or saved login can report: Claude Code's `/usage`
//! command, and Factory's billing limits read with the login the `droid` CLI keeps.

use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::time::{Duration, Instant, SystemTime};

use aes_gcm::aead::{Aead, KeyInit, consts::U16};
use aes_gcm::{AesGcm, Nonce, aes::Aes256};
use base64::Engine as _;
use zeron_proto::{AgentAuthKind, AgentUsageWindow, HarnessId};

use super::{
    AgentAccounts, BASE64, BASE64_URL, NoCredentials, ProbeError, Slot, SlotProfile, UsageSnapshot,
    lock, probe_json, schema_error, slot_id_for, str_field,
};

pub(super) const FACTORY_LIMITS_URL: &str = "https://api.factory.ai/api/billing/limits";
const CLI_TIMEOUT: Duration = Duration::from_secs(20);
#[cfg(target_os = "linux")]
const KEYRING_TIMEOUT: Duration = Duration::from_secs(5);
const LOGIN_RETRY: Duration = Duration::from_secs(5 * 60);
const ACCOUNT_KEY: &str = "droid";

pub(super) struct CachedDroidLogin {
    file: PathBuf,
    stamp: (SystemTime, u64),
    at: Instant,
    login: Option<DroidLogin>,
}

#[derive(Clone)]
struct DroidLogin {
    access_token: String,
    email: Option<String>,
}

impl AgentAccounts {
    pub(super) async fn claude_cli_usage(&self) -> Option<UsageSnapshot> {
        let cli = match lock(&self.inner.cli_overrides).get(&HarnessId::ClaudeCode) {
            Some(path) => path.clone(),
            None => zeron_harness::ClaudeHarness::new().resolve_executable().ok()?,
        };
        let mut command = tokio::process::Command::new(cli);
        command
            .args([
                "--print",
                "/usage",
                "--output-format",
                "json",
                "--no-session-persistence",
                "--setting-sources",
                "",
                "--strict-mcp-config",
            ])
            .current_dir(std::env::temp_dir())
            .env("TZ", "UTC")
            .env_remove("CLAUDECODE")
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .kill_on_drop(true);
        #[cfg(windows)]
        {
            const CREATE_NO_WINDOW: u32 = 0x0800_0000;
            command.creation_flags(CREATE_NO_WINDOW);
        }
        let output = tokio::time::timeout(CLI_TIMEOUT, command.output())
            .await
            .ok()?
            .ok()?;
        let reply: serde_json::Value = serde_json::from_slice(&output.stdout).ok()?;
        let windows =
            zeron_proto::plan_usage::claude_cli(reply["result"].as_str()?, chrono::Utc::now())?;
        Some(UsageSnapshot {
            windows,
            plan_label: None,
            codex_reset_credits: None,
        })
    }

    /// Never kept on disk: the login stays Droid's, and only its short-lived token is held here.
    pub(super) async fn droid_slot(&self) -> Option<Slot> {
        let home = self.inner.config.factory_home.clone();
        let (file, stamp) = newest_login(&home)?;
        let cached = lock(&self.inner.droid_login)
            .as_ref()
            .filter(|c| c.file == file && c.stamp == stamp)
            .filter(|c| c.login.is_some() || c.at.elapsed() < LOGIN_RETRY)
            .map(|c| c.login.clone());
        let login = match cached {
            Some(login) => login,
            None => {
                let login = read_login(&home, &file).await;
                if login.is_none() {
                    tracing::warn!("Droid's saved login could not be read; its usage is unavailable");
                }
                *lock(&self.inner.droid_login) = Some(CachedDroidLogin {
                    file,
                    stamp,
                    at: Instant::now(),
                    login: login.clone(),
                });
                login
            }
        }?;
        Some(Slot {
            id: slot_id_for(HarnessId::Droid, ACCOUNT_KEY),
            harness: HarnessId::Droid,
            account_key: ACCOUNT_KEY.into(),
            profile: SlotProfile {
                email: login.email.unwrap_or_else(|| "Factory".into()),
                display_name: None,
                organization: None,
                plan: None,
                auth_kind: AgentAuthKind::Oauth,
            },
            credentials: serde_json::json!({ "accessToken": login.access_token }),
            claude_config: None,
            saved_at: 0,
            created_at: None,
            store_key: None,
            credentials_verified: false,
            source_fingerprint: None,
        })
    }

    pub(super) async fn droid_usage(&self, slot: &Slot) -> Result<UsageSnapshot, ProbeError> {
        let token = str_field(&slot.credentials, "accessToken").ok_or(ProbeError::NoCredentials {
            why: NoCredentials::Missing,
        })?;
        // Renewing would rotate the refresh token under the running droid and sign it out.
        if token_claims(&token)
            .and_then(|claims| claims["exp"].as_i64())
            .is_some_and(|exp| exp <= chrono::Utc::now().timestamp())
        {
            return Err(ProbeError::Unauthorized { status: 401 });
        }
        let body = probe_json(
            "droid",
            "usage",
            self.inner
                .http
                .get(&self.inner.endpoints.factory_limits)
                .bearer_auth(token),
        )
        .await?;
        factory_windows(&body)
            .map(|windows| UsageSnapshot {
                windows,
                plan_label: None,
                codex_reset_credits: None,
            })
            .ok_or_else(|| schema_error("droid", &body))
    }
}

fn factory_windows(body: &serde_json::Value) -> Option<Vec<AgentUsageWindow>> {
    body.get("usesTokenRateLimitsBilling")?;
    let mut windows = Vec::new();
    for (pool, prefix) in [("standard", ""), ("core", "Core ")] {
        for (key, label) in [("fiveHour", "Session"), ("weekly", "Week"), ("monthly", "Month")] {
            let window = &body["limits"][pool][key];
            if window["unlimited"].as_bool() == Some(true) {
                continue;
            }
            let Some(used) = window["usedPercent"].as_f64() else {
                continue;
            };
            if pool == "core" && used <= 0. {
                continue;
            }
            windows.push(AgentUsageWindow {
                label: format!("{prefix}{label}"),
                used_fraction: (used / 100.).clamp(0., 1.) as f32,
                resets_at: super::parse_when(window.get("windowEnd")),
            });
        }
    }
    Some(windows)
}

fn newest_login(home: &Path) -> Option<(PathBuf, (SystemTime, u64))> {
    ["auth.v2.keyring", "auth.v2.file"]
        .into_iter()
        .filter_map(|name| {
            let file = home.join(name);
            let meta = std::fs::metadata(&file).ok()?;
            Some((file, (meta.modified().ok()?, meta.len())))
        })
        .max_by_key(|(_, (modified, _))| *modified)
}

async fn read_login(home: &Path, file: &Path) -> Option<DroidLogin> {
    let key = if file.ends_with("auth.v2.keyring") {
        keyring_key().await?
    } else {
        std::fs::read_to_string(home.join("auth.v2.key")).ok()?
    };
    decrypt_login(&std::fs::read_to_string(file).ok()?, &key)
}

#[cfg(target_os = "linux")]
async fn keyring_key() -> Option<String> {
    let lookup = tokio::process::Command::new("secret-tool")
        .args(["lookup", "service", "Factory CLI", "account", "auth-encryption-key"])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .kill_on_drop(true)
        .output();
    let output = tokio::time::timeout(KEYRING_TIMEOUT, lookup).await.ok()?.ok()?;
    output
        .status
        .success()
        .then(|| String::from_utf8(output.stdout).ok())
        .flatten()
}

#[cfg(not(target_os = "linux"))]
async fn keyring_key() -> Option<String> {
    None
}

fn decrypt_login(sealed: &str, key: &str) -> Option<DroidLogin> {
    let mut parts = sealed.trim().split(':').map(|part| BASE64.decode(part).ok());
    let (iv, tag, mut data) = (parts.next()??, parts.next()??, parts.next()??);
    if iv.len() != 16 || tag.len() != 16 {
        return None;
    }
    data.extend_from_slice(&tag);
    let cipher = AesGcm::<Aes256, U16>::new_from_slice(&BASE64.decode(key.trim()).ok()?).ok()?;
    let plain = cipher
        .decrypt(Nonce::<U16>::from_slice(&iv), data.as_slice())
        .ok()?;
    let login: serde_json::Value = serde_json::from_slice(&plain).ok()?;
    let access_token = str_field(&login, "access_token")?;
    let email = token_claims(&access_token).and_then(|claims| str_field(&claims, "email"));
    Some(DroidLogin {
        access_token,
        email,
    })
}

fn token_claims(token: &str) -> Option<serde_json::Value> {
    let payload = token.split('.').nth(1)?;
    serde_json::from_slice(&BASE64_URL.decode(payload.trim_end_matches('=')).ok()?).ok()
}

#[cfg(test)]
mod tests {
    use super::super::{AgentAccountsConfig, ProbeEndpoints};
    use super::*;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    const KEY: [u8; 32] = [7; 32];

    fn token(exp: i64) -> String {
        let claims = serde_json::json!({ "email": "me@example.com", "exp": exp });
        format!("h.{}.s", BASE64_URL.encode(claims.to_string()))
    }

    fn seal(token: &str) -> String {
        let iv = [3u8; 16];
        let login = serde_json::json!({ "access_token": token, "refresh_token": "r" });
        let sealed = AesGcm::<Aes256, U16>::new_from_slice(&KEY)
            .unwrap()
            .encrypt(Nonce::<U16>::from_slice(&iv), login.to_string().as_bytes())
            .unwrap();
        let (data, tag) = sealed.split_at(sealed.len() - 16);
        [&iv[..], tag, data].map(|part| BASE64.encode(part)).join(":")
    }

    fn accounts(root: &Path, limits: String) -> AgentAccounts {
        let config = AgentAccountsConfig::isolated(root);
        std::fs::create_dir_all(&config.factory_home).unwrap();
        std::fs::write(config.factory_home.join("auth.v2.key"), BASE64.encode(KEY)).unwrap();
        let endpoints = ProbeEndpoints {
            factory_limits: limits,
            ..Default::default()
        };
        AgentAccounts::with_endpoints(config, endpoints, Default::default())
    }

    #[test]
    fn a_wrong_key_or_a_damaged_file_reads_as_no_login() {
        let sealed = seal(&token(0));
        assert!(decrypt_login(&sealed, &BASE64.encode(KEY)).is_some());
        assert!(decrypt_login(&sealed, &BASE64.encode([8u8; 32])).is_none());
        assert!(decrypt_login("nonsense", &BASE64.encode(KEY)).is_none());
        assert!(decrypt_login("", "").is_none());
    }

    #[test]
    fn factory_windows_skip_unlimited_and_need_a_known_reply() {
        let windows = factory_windows(&serde_json::json!({
            "usesTokenRateLimitsBilling": true,
            "limits": {
                "standard": {
                    "fiveHour": { "usedPercent": 1, "windowEnd": "2027-01-02T05:21:57.579Z" },
                    "weekly": { "usedPercent": 4, "windowEnd": null, "unlimited": true },
                    "monthly": { "usedPercent": 156, "windowEnd": null },
                },
                "core": { "monthly": { "usedPercent": 47, "windowEnd": null } },
            },
        }))
        .unwrap();
        let seen: Vec<_> = windows.iter().map(|w| (w.label.as_str(), w.used_fraction)).collect();
        assert_eq!(seen, [("Session", 0.01), ("Month", 1.), ("Core Month", 0.47)]);
        assert!(windows[0].resets_at.is_some());
        assert!(factory_windows(&serde_json::json!({ "error": "x" })).is_none());
    }

    #[tokio::test]
    async fn droid_usage_is_listed_from_its_saved_login() {
        let root = tempfile::tempdir().unwrap();
        let server = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let accounts = accounts(root.path(), format!("http://{}", server.local_addr().unwrap()));
        let token = token(chrono::Utc::now().timestamp() + 3600);
        let sealed = seal(&token);
        let file = accounts.inner.config.factory_home.join("auth.v2.file");
        std::fs::write(&file, &sealed).unwrap();
        let served = tokio::spawn(async move {
            let (mut socket, _) = server.accept().await.unwrap();
            let mut request = vec![0; 8192];
            let read = socket.read(&mut request).await.unwrap();
            let body = r#"{"usesTokenRateLimitsBilling":true,"limits":{"standard":{"weekly":{"usedPercent":25,"windowEnd":null}}}}"#;
            let reply = format!("HTTP/1.1 200 OK\r\ncontent-type: application/json\r\ncontent-length: {}\r\nconnection: close\r\n\r\n{body}", body.len());
            socket.write_all(reply.as_bytes()).await.unwrap();
            String::from_utf8_lossy(&request[..read]).into_owned()
        });
        let listed = accounts.list(true).await.unwrap();
        let droid = listed.accounts.iter().find(|a| a.harness == HarnessId::Droid).unwrap();
        assert_eq!(droid.email.as_deref(), Some("me@example.com"));
        assert!(droid.active && !droid.switchable);
        assert_eq!(droid.usage_windows[0].used_fraction, 0.25);
        assert!(served.await.unwrap().contains(&format!("Bearer {token}")));
        assert_eq!(std::fs::read_to_string(&file).unwrap(), sealed);
    }

    #[tokio::test]
    async fn an_expired_droid_login_is_reported_without_a_request() {
        let root = tempfile::tempdir().unwrap();
        let accounts = accounts(root.path(), "http://127.0.0.1:1".into());
        std::fs::write(accounts.inner.config.factory_home.join("auth.v2.file"), seal(&token(1))).unwrap();
        let listed = accounts.list(true).await.unwrap();
        let droid = listed.accounts.iter().find(|a| a.harness == HarnessId::Droid).unwrap();
        assert_eq!(
            droid.usage_error.as_deref(),
            Some("Session expired — it refreshes the next time droid runs")
        );
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn claude_reports_its_own_usage() {
        use std::os::unix::fs::PermissionsExt;
        let root = tempfile::tempdir().unwrap();
        let accounts = accounts(root.path(), String::new());
        let cli = root.path().join("claude");
        std::fs::write(&cli, "#!/bin/sh\necho '{\"result\":\"Current session: 40% used · resets Jan 2, 2:40am (UTC)\"}'\n").unwrap();
        std::fs::set_permissions(&cli, std::fs::Permissions::from_mode(0o755)).unwrap();
        accounts.override_cli(HarnessId::ClaudeCode, &cli);
        let usage = accounts.claude_cli_usage().await.unwrap();
        assert_eq!(usage.windows[0].label, "Session");
        assert_eq!(usage.windows[0].used_fraction, 0.4);
    }
}
