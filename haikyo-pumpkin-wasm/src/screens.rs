//! Prints recebidos, guardados só por `screenshot_ttl_secs`.

use std::io;
use std::path::Path;
use std::time::{Duration, SystemTime};
use uuid::Uuid;

/// Nome aleatório, sem dizer de quem é o print.
pub fn save(dir: &Path, jpeg: &[u8]) -> io::Result<String> {
    std::fs::create_dir_all(dir)?;
    let name = format!("{}.jpg", Uuid::new_v4().simple());
    std::fs::write(dir.join(&name), jpeg)?;
    Ok(name)
}

pub fn sweep(dir: &Path, now: SystemTime, ttl: Duration) {
    let Ok(entries) = std::fs::read_dir(dir) else {
        return;
    };
    for path in entries.flatten().map(|entry| entry.path()) {
        let old = path
            .metadata()
            .and_then(|meta| meta.modified())
            .is_ok_and(|saved| now.duration_since(saved).is_ok_and(|age| age >= ttl));
        if old && path.extension().is_some_and(|ext| ext == "jpg") {
            let _ = std::fs::remove_file(path);
        }
    }
}
