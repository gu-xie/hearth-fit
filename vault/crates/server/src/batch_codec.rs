//! Optional framing *inside* authenticated phone uploads. Never inflate relay input
//! until the existing v2 sender and path checks have succeeded.
use flate2::{Decompress, FlushDecompress, Status};
const MAX: usize = 8 << 20;

pub(crate) fn decode(path: &str, body: Vec<u8>) -> Result<Vec<u8>, ()> {
    if !matches!(path, "/api/v1/sync/canonical/health" | "/api/v1/sync/push")
        || !body.starts_with(b"HFZ1")
    {
        return Ok(body);
    }
    let size = u32::from_be_bytes(body.get(4..8).ok_or(())?.try_into().map_err(|_| ())?) as usize;
    if !(1..=MAX).contains(&size) {
        return Err(());
    }
    let mut out = vec![0; size + 1];
    let mut stream = Decompress::new(false);
    let status = stream
        .decompress(&body[8..], &mut out, FlushDecompress::Finish)
        .map_err(|_| ())?;
    if status != Status::StreamEnd
        || stream.total_out() != size as u64
        || stream.total_in() != (body.len() - 8) as u64
    {
        return Err(());
    }
    out.truncate(size);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn swift_raw_deflate_vector_and_strict_lengths() {
        let path = "/api/v1/sync/canonical/health";
        let mut b = b"HFZ1".to_vec();
        b.extend_from_slice(&500u32.to_be_bytes());
        // Foundation NSData.compressed(using: .zlib), 500 ASCII A bytes.
        b.extend_from_slice(&[115, 116, 28, 5, 35, 13, 0, 0]);
        assert_eq!(decode(path, b.clone()).unwrap(), vec![65; 500]);
        assert_eq!(decode("/other", b.clone()).unwrap(), b);
        assert_eq!(decode(path, b"{}".to_vec()).unwrap(), b"{}");
        for size in [0, 499, 501, u32::MAX] {
            let mut bad = b.clone();
            bad[4..8].copy_from_slice(&size.to_be_bytes());
            assert!(decode(path, bad).is_err());
        }
        for n in 4..b.len() {
            assert!(decode(path, b[..n].to_vec()).is_err());
        }
        b.push(0);
        assert!(decode(path, b).is_err());
    }
}
