use zeron_client::rewind as zr;

#[derive(Debug, Clone, uniffi::Record)]
pub struct RewindPreview {
    pub messages: u32,
    pub files: Option<RewindFiles>,
    pub working_beside: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct RewindFiles {
    pub files: Vec<RewindFile>,
    pub total: u32,
    pub state: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct RewindFile {
    pub path: String,
    pub change: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Rewound {
    pub text: String,
    /// Files put back, when that was asked for.
    pub restored: Option<u32>,
    pub left: u32,
}

impl From<zr::RewindPreview> for RewindPreview {
    fn from(p: zr::RewindPreview) -> Self {
        Self {
            messages: p.messages,
            files: p.files.map(|f| RewindFiles {
                files: f
                    .files
                    .into_iter()
                    .map(|f| RewindFile { path: f.path, change: f.change })
                    .collect(),
                total: f.total,
                state: f.state,
            }),
            working_beside: p.working_beside,
        }
    }
}

impl From<zr::Rewound> for Rewound {
    fn from(r: zr::Rewound) -> Self {
        Self {
            text: r.text,
            restored: r.files.as_ref().map(|f| f.restored),
            left: r.files.map_or(0, |f| f.left.len() as u32),
        }
    }
}
