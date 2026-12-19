use pulldown_cmark::{Options, Parser};

/// Fase 0 skeleton: verifies pulldown-cmark ENABLE_MATH parsing works cleanly.
pub fn parse_markdown_has_math(input: &str) -> bool {
    let mut opts = Options::empty();
    opts.insert(Options::ENABLE_MATH);
    opts.insert(Options::ENABLE_TABLES);
    opts.insert(Options::ENABLE_TASKLISTS);

    Parser::new_ext(input, opts).any(|ev| {
        matches!(
            ev,
            pulldown_cmark::Event::InlineMath(_) | pulldown_cmark::Event::DisplayMath(_)
        )
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_math_detection() {
        assert!(parse_markdown_has_math("Rumus: $E = mc^2$"));
        assert!(!parse_markdown_has_math("Catatan biasa tanpa rumus."));
    }
}
