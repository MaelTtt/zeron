pub const DEFAULT_EDGE_URL: &str = "https://edge.zeron.sh";

pub const DEFAULT_WORKOS_CLIENT_ID: &str = "client_01KWD0EAKZKD50YCQJNYSRE4BY";

fn var(name: &str) -> Option<String> {
    std::env::var(name).ok().filter(|s| !s.trim().is_empty())
}

pub fn edge_url_from_env() -> String {
    var("ZERON_EDGE_URL")
        .or_else(|| crate::selfhost::load(&crate::paths::data_dir()).map(|link| link.edge))
        .unwrap_or_else(|| DEFAULT_EDGE_URL.into())
}

/// The linked server's token, unless `ZERON_EDGE_URL` points somewhere else:
/// the token must never reach another server.
pub fn edge_token_from_env() -> Option<String> {
    var("ZERON_EDGE_TOKEN").or_else(|| {
        let link = crate::selfhost::load(&crate::paths::data_dir())?;
        var("ZERON_EDGE_URL")
            .is_none_or(|edge| edge.trim().trim_end_matches('/') == link.edge)
            .then_some(link.token)
    })
}

pub fn workos_client_id_from_env(edge_token: &Option<String>) -> Option<String> {
    match std::env::var("ZERON_WORKOS_CLIENT_ID") {
        Ok(v) if v.trim().is_empty() => None,
        Ok(v) => Some(v),
        Err(_) if edge_token.is_some() => None,
        Err(_) => Some(DEFAULT_WORKOS_CLIENT_ID.into()),
    }
}

pub fn ipc_port_from_env() -> u16 {
    ipc_port_from(std::env::var("ZERON_IPC_PORT").ok().as_deref())
}

pub fn ipc_port_from(value: Option<&str>) -> u16 {
    value.and_then(|p| p.parse().ok()).unwrap_or(DEFAULT_IPC_PORT)
}

pub const DEFAULT_IPC_PORT: u16 = 27654;
