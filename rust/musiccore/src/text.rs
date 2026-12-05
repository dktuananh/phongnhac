use unicode_normalization::{char::is_combining_mark, UnicodeNormalization};

/// Chuẩn hoá chuỗi để tìm kiếm: bỏ dấu (kể cả `đ` → `d`), chữ thường,
/// gộp khoảng trắng. "Sơn Tùng M-TP" → "son tung m-tp".
pub fn fold(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut last_space = true;
    for c in input.nfd() {
        if is_combining_mark(c) {
            continue;
        }
        let c = match c {
            'đ' | 'Đ' => 'd',
            _ => c,
        };
        if c.is_whitespace() {
            if !last_space {
                out.push(' ');
                last_space = true;
            }
            continue;
        }
        out.extend(c.to_lowercase());
        last_space = false;
    }
    if out.ends_with(' ') {
        out.pop();
    }
    out
}

#[uniffi::export]
pub fn fold_for_search(input: String) -> String {
    fold(&input)
}

#[cfg(test)]
mod tests {
    use super::fold;

    #[test]
    fn removes_vietnamese_diacritics() {
        assert_eq!(fold("Sơn Tùng M-TP"), "son tung m-tp");
        assert_eq!(fold("Đen Vâu"), "den vau");
        assert_eq!(fold("Hà Nội mùa thu"), "ha noi mua thu");
        assert_eq!(fold("ĐƯỜNG ĐẾN NGÀY VINH QUANG"), "duong den ngay vinh quang");
    }

    #[test]
    fn collapses_whitespace() {
        assert_eq!(fold("  a \t  b\n"), "a b");
        assert_eq!(fold(""), "");
    }

    #[test]
    fn handles_precomposed_and_decomposed_input() {
        // "ế" dựng sẵn và "e" + dấu mũ + dấu sắc tổ hợp phải cho cùng kết quả.
        assert_eq!(fold("Thế"), fold("The\u{0302}\u{0301}"));
    }
}
