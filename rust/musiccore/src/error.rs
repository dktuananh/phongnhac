#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum CoreError {
    #[error("Lỗi cơ sở dữ liệu: {msg}")]
    Database { msg: String },
    #[error("Lỗi đọc/ghi file: {msg}")]
    Io { msg: String },
}

impl From<rusqlite::Error> for CoreError {
    fn from(e: rusqlite::Error) -> Self {
        CoreError::Database { msg: e.to_string() }
    }
}
