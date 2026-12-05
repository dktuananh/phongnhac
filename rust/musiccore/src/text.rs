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

/// Khoá sắp xếp: như [`fold`] nhưng các dãy số được đệm 0 bên trái để so sánh theo
/// giá trị ("Bài 7" < "Bài 19") — sắp xếp tự nhiên.
pub fn sort_key(input: &str) -> String {
    fn flush(out: &mut String, digits: &mut String) {
        if digits.is_empty() {
            return;
        }
        let trimmed = digits.trim_start_matches('0');
        let value = if trimmed.is_empty() { "0" } else { trimmed };
        for _ in value.len()..10 {
            out.push('0');
        }
        out.push_str(value);
        digits.clear();
    }
    let folded = fold(input);
    let mut out = String::with_capacity(folded.len() + 16);
    let mut digits = String::new();
    for c in folded.chars() {
        if c.is_ascii_digit() {
            digits.push(c);
        } else {
            flush(&mut out, &mut digits);
            out.push(c);
        }
    }
    flush(&mut out, &mut digits);
    out
}

#[uniffi::export]
pub fn fold_for_search(input: String) -> String {
    fold(&input)
}

#[cfg(test)]
mod tests {
    use super::{fold, sort_key};

    #[test]
    fn natural_sort_orders_numbers_by_value() {
        assert!(sort_key("Biển Xa 7") < sort_key("Biển Xa 19"));
        assert!(sort_key("Track 002") < sort_key("Track 10"));
        assert!(sort_key("Đường") > sort_key("Dao") && sort_key("Đường") < sort_key("Hà Nội"));
        assert_eq!(sort_key("Bài 007"), sort_key("bai 7"));
    }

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
