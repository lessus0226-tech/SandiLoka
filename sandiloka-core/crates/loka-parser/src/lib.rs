use pulldown_cmark::{CodeBlockKind, Event, HeadingLevel, Options, Parser, Tag, TagEnd};

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum NativeBlockKind {
    Heading,
    Paragraph,
    CodeBlock,
    Quote,
    BulletItem,
    TaskItem,
    Divider,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NativeBlock {
    pub kind: NativeBlockKind,
    pub level: u8,
    pub text: String,
    pub extra: String,
    pub checked: bool,
    pub task_index: i32,
}

/// Removes `:::secret ... :::` blocks and inline `||...||` spans outside fenced code blocks
/// so that FTS5 search never leaks or indexes secret content.
pub fn strip_secrets_markdown(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut in_secret_block = false;
    let mut in_fence = false;

    for line in input.lines() {
        let trimmed = line.trim();
        if !in_secret_block && (trimmed.starts_with("```") || trimmed.starts_with("~~~")) {
            in_fence = !in_fence;
            out.push_str(line);
            out.push('\n');
            continue;
        }
        if !in_fence {
            if !in_secret_block && trimmed.starts_with(":::secret") {
                in_secret_block = true;
                continue;
            }
            if in_secret_block {
                if trimmed == ":::" {
                    in_secret_block = false;
                }
                continue;
            }
            out.push_str(&strip_inline_secrets(line));
            out.push('\n');
        } else {
            out.push_str(line);
            out.push('\n');
        }
    }
    out
}

fn strip_inline_secrets(line: &str) -> String {
    let mut res = String::with_capacity(line.len());
    let mut rest = line;
    while let Some(start) = rest.find("||") {
        res.push_str(&rest[..start]);
        let after = &rest[start + 2..];
        if let Some(end) = after.find("||") {
            res.push(' ');
            rest = &after[end + 2..];
        } else {
            res.push_str("||");
            rest = after;
        }
    }
    res.push_str(rest);
    res
}

fn md_options() -> Options {
    let mut opts = Options::empty();
    opts.insert(Options::ENABLE_MATH);
    opts.insert(Options::ENABLE_TABLES);
    opts.insert(Options::ENABLE_TASKLISTS);
    opts.insert(Options::ENABLE_STRIKETHROUGH);
    opts
}

/// Extracts plain text for FTS5 indexing via pulldown-cmark AST after stripping secrets.
pub fn extract_plain_text_for_fts(body_md: &str) -> String {
    let sanitized = strip_secrets_markdown(body_md);
    let mut out = String::new();
    for ev in Parser::new_ext(&sanitized, md_options()) {
        match ev {
            Event::Text(t)
            | Event::Code(t)
            | Event::InlineMath(t)
            | Event::DisplayMath(t) => {
                if !out.is_empty() && !out.ends_with(' ') && !out.ends_with('\n') {
                    out.push(' ');
                }
                out.push_str(&t);
            }
            Event::SoftBreak | Event::HardBreak | Event::Rule => out.push('\n'),
            Event::End(
                TagEnd::Paragraph
                | TagEnd::Heading(_)
                | TagEnd::Item
                | TagEnd::CodeBlock
                | TagEnd::BlockQuote(_),
            ) => out.push('\n'),
            _ => {}
        }
    }
    out.trim().to_string()
}

/// Parses Markdown into lightweight blocks for Mode 1 (Baca Cepat Native LazyColumn).
pub fn parse_native_blocks(body_md: &str) -> Vec<NativeBlock> {
    let mut blocks = Vec::new();
    let parser = Parser::new_ext(body_md, md_options());

    let mut current_heading_level: Option<u8> = None;
    let mut in_paragraph = false;
    let mut in_code_block = false;
    let mut code_lang = String::new();
    let mut in_blockquote = false;
    let mut in_list_item = false;
    let mut pending_task: Option<(bool, i32)> = None;
    let mut task_counter: i32 = 0;
    let mut buf = String::new();

    for ev in parser {
        match ev {
            Event::Start(Tag::Heading { level, .. }) => {
                flush_text_block(&mut blocks, NativeBlockKind::Paragraph, 0, &mut buf);
                current_heading_level = Some(heading_to_u8(level));
                buf.clear();
            }
            Event::End(TagEnd::Heading(_)) => {
                let lvl = current_heading_level.take().unwrap_or(1);
                flush_text_block(&mut blocks, NativeBlockKind::Heading, lvl, &mut buf);
            }
            Event::Start(Tag::CodeBlock(kind)) => {
                flush_text_block(&mut blocks, NativeBlockKind::Paragraph, 0, &mut buf);
                in_code_block = true;
                code_lang = match kind {
                    CodeBlockKind::Fenced(lang) => lang.to_string(),
                    CodeBlockKind::Indented => String::new(),
                };
                buf.clear();
            }
            Event::End(TagEnd::CodeBlock) => {
                in_code_block = false;
                let code = buf.trim_end_matches('\n').to_string();
                buf.clear();
                blocks.push(NativeBlock {
                    kind: NativeBlockKind::CodeBlock,
                    level: 0,
                    text: code,
                    extra: std::mem::take(&mut code_lang),
                    checked: false,
                    task_index: -1,
                });
            }
            Event::Start(Tag::BlockQuote(_)) => {
                flush_text_block(&mut blocks, NativeBlockKind::Paragraph, 0, &mut buf);
                in_blockquote = true;
                buf.clear();
            }
            Event::End(TagEnd::BlockQuote(_)) => {
                in_blockquote = false;
                flush_text_block(&mut blocks, NativeBlockKind::Quote, 0, &mut buf);
            }
            Event::Start(Tag::Item) => {
                flush_text_block(&mut blocks, NativeBlockKind::Paragraph, 0, &mut buf);
                in_list_item = true;
                pending_task = None;
                buf.clear();
            }
            Event::End(TagEnd::Item) => {
                in_list_item = false;
                let text = buf.trim().to_string();
                buf.clear();
                if let Some((checked, idx)) = pending_task.take() {
                    blocks.push(NativeBlock {
                        kind: NativeBlockKind::TaskItem,
                        level: 0,
                        text,
                        extra: String::new(),
                        checked,
                        task_index: idx,
                    });
                } else if !text.is_empty() {
                    blocks.push(NativeBlock {
                        kind: NativeBlockKind::BulletItem,
                        level: 0,
                        text,
                        extra: String::new(),
                        checked: false,
                        task_index: -1,
                    });
                }
            }
            Event::TaskListMarker(checked) => {
                pending_task = Some((checked, task_counter));
                task_counter += 1;
            }
            Event::Start(Tag::Paragraph) => {
                if !in_list_item && !in_blockquote && current_heading_level.is_none() {
                    in_paragraph = true;
                    buf.clear();
                }
            }
            Event::End(TagEnd::Paragraph) => {
                if in_paragraph {
                    in_paragraph = false;
                    flush_text_block(&mut blocks, NativeBlockKind::Paragraph, 0, &mut buf);
                } else if in_blockquote && !buf.ends_with('\n') {
                    buf.push('\n');
                }
            }
            Event::Rule => {
                flush_text_block(&mut blocks, NativeBlockKind::Paragraph, 0, &mut buf);
                blocks.push(NativeBlock {
                    kind: NativeBlockKind::Divider,
                    level: 0,
                    text: String::new(),
                    extra: String::new(),
                    checked: false,
                    task_index: -1,
                });
            }
            Event::Text(t) => buf.push_str(&t),
            Event::Code(c) => {
                buf.push('`');
                buf.push_str(&c);
                buf.push('`');
            }
            Event::InlineMath(m) => {
                buf.push('$');
                buf.push_str(&m);
                buf.push('$');
            }
            Event::DisplayMath(m) => {
                buf.push_str("$$");
                buf.push_str(&m);
                buf.push_str("$$");
            }
            Event::SoftBreak => {
                if in_code_block {
                    buf.push('\n');
                } else {
                    buf.push(' ');
                }
            }
            Event::HardBreak => buf.push('\n'),
            _ => {}
        }
    }

    if !buf.trim().is_empty() {
        flush_text_block(&mut blocks, NativeBlockKind::Paragraph, 0, &mut buf);
    }
    blocks
}

fn flush_text_block(
    blocks: &mut Vec<NativeBlock>,
    kind: NativeBlockKind,
    level: u8,
    buf: &mut String,
) {
    let text = buf.trim().to_string();
    buf.clear();
    if !text.is_empty() {
        blocks.push(NativeBlock {
            kind,
            level,
            text,
            extra: String::new(),
            checked: false,
            task_index: -1,
        });
    }
}

fn heading_to_u8(level: HeadingLevel) -> u8 {
    match level {
        HeadingLevel::H1 => 1,
        HeadingLevel::H2 => 2,
        HeadingLevel::H3 => 3,
        HeadingLevel::H4 => 4,
        HeadingLevel::H5 => 5,
        HeadingLevel::H6 => 6,
    }
}

/// Mutates a checklist marker (`[ ]` <-> `[x]`) at `item_index` using UTF-8 byte offsets.
pub fn toggle_checklist_item_utf8(body_md: &str, item_index: usize) -> Result<String, String> {
    let mut current_idx = 0usize;
    let mut target_range = None;
    let mut target_checked = false;

    for (ev, range) in Parser::new_ext(body_md, md_options()).into_offset_iter() {
        if let Event::TaskListMarker(checked) = ev {
            if current_idx == item_index {
                target_range = Some(range);
                target_checked = checked;
                break;
            }
            current_idx += 1;
        }
    }

    let range = target_range.ok_or_else(|| format!("Checklist index {item_index} out of bounds"))?;
    let slice = body_md
        .get(range.clone())
        .ok_or_else(|| "Invalid UTF-8 offset range".to_string())?;

    let replacement = if target_checked { "[ ]" } else { "[x]" };
    if !slice.starts_with('[') || !slice.ends_with(']') {
        return Err(format!("Unexpected task marker slice: {slice}"));
    }

    let mut updated = String::with_capacity(body_md.len());
    updated.push_str(&body_md[..range.start]);
    updated.push_str(replacement);
    updated.push_str(&body_md[range.end..]);
    Ok(updated)
}

/// Fase 0 compatibility helper.
pub fn parse_markdown_has_math(input: &str) -> bool {
    Parser::new_ext(input, md_options()).any(|ev| {
        matches!(
            ev,
            Event::InlineMath(_) | Event::DisplayMath(_)
        )
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_strip_secrets_for_fts() {
        let md = "Catatan biasa ||rahasia inline|| lanjut.\n:::secret\nPIN: 999999\n:::\nSelesai.";
        let plain = extract_plain_text_for_fts(md);
        assert!(plain.contains("Catatan biasa"));
        assert!(plain.contains("Selesai"));
        assert!(!plain.contains("rahasia inline"));
        assert!(!plain.contains("999999"));
    }

    #[test]
    fn test_parse_native_blocks_and_checklist_toggle() {
        let md = "# Judul\n\nParagraf awal.\n\n- [ ] Tugas A\n- [x] Tugas B\n\n```rust\nfn main() {}\n```";
        let blocks = parse_native_blocks(md);
        assert_eq!(blocks[0].kind, NativeBlockKind::Heading);
        assert_eq!(blocks[0].level, 1);
        assert_eq!(blocks[2].kind, NativeBlockKind::TaskItem);
        assert!(!blocks[2].checked);
        assert_eq!(blocks[2].task_index, 0);
        assert_eq!(blocks[3].kind, NativeBlockKind::TaskItem);
        assert!(blocks[3].checked);
        assert_eq!(blocks[3].task_index, 1);
        assert_eq!(blocks[4].kind, NativeBlockKind::CodeBlock);
        assert_eq!(blocks[4].extra, "rust");

        let toggled = toggle_checklist_item_utf8(md, 0).unwrap();
        assert!(toggled.contains("- [x] Tugas A"));
        let toggled_back = toggle_checklist_item_utf8(&toggled, 0).unwrap();
        assert!(toggled_back.contains("- [ ] Tugas A"));
    }

    #[test]
    fn test_math_detection() {
        assert!(parse_markdown_has_math("Rumus: $E = mc^2$"));
        assert!(!parse_markdown_has_math("Catatan biasa tanpa rumus."));
    }
}
