//! POSIX fadvise page-cache hygiene. 1:1 port of
//! `server/src/platform/page-cache.js` (adviseSequential / adviseWillNeed /
//! adviseDontNeed) via `libc::posix_fadvise`.

pub fn advise_sequential(fd: i32) -> bool {
    unsafe { libc::posix_fadvise(fd, 0, 0, libc::POSIX_FADV_SEQUENTIAL) == 0 }
}

pub fn advise_willneed(fd: i32, offset: u64, len: u64) -> bool {
    unsafe {
        libc::posix_fadvise(
            fd,
            offset as libc::off_t,
            len as libc::off_t,
            libc::POSIX_FADV_WILLNEED,
        ) == 0
    }
}

pub fn advise_dontneed(fd: i32, offset: u64, len: u64, whole_file: bool) -> bool {
    let _ = whole_file;
    unsafe {
        libc::posix_fadvise(
            fd,
            offset as libc::off_t,
            len as libc::off_t,
            libc::POSIX_FADV_DONTNEED,
        ) == 0
    }
}

pub fn page_cache_status() -> serde_json::Value {
    serde_json::json!({
        "isSupported": true,
        "platform": std::env::consts::OS,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fadvise_is_safe_on_regular_files() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("f");
        std::fs::write(&path, b"hello").unwrap();
        use std::os::unix::io::AsRawFd;
        let f = std::fs::File::open(&path).unwrap();
        // fadvise may be a no-op on some filesystems; it must never fail
        // catastrophically.
        let _ = advise_sequential(f.as_raw_fd());
        let _ = advise_willneed(f.as_raw_fd(), 0, 5);
        let _ = advise_dontneed(f.as_raw_fd(), 0, 5, true);
    }

    #[test]
    fn status_shape() {
        let s = page_cache_status();
        assert_eq!(s["isSupported"], serde_json::json!(true));
    }
}
