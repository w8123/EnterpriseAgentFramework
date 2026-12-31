import { Tokenizer, TokenizerMode, type TokenHandler } from 'parse5';

const BLOCKS = new Set(['p', 'div', 'li', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6']);

/** Extract plain text in source order, without constructing or walking an untrusted DOM. */
export function extractHtmlText(source: string): string {
  const parts: string[] = [];
  let hidden: string | undefined;
  const text: TokenHandler['onCharacter'] = token => {
    if (!hidden) parts.push(token.chars);
  };
  const tokenizer = new Tokenizer({}, {
    onStartTag({ tagName }) {
      if (tagName === 'script' || tagName === 'style') {
        hidden = tagName;
        tokenizer.state = tagName === 'script' ? TokenizerMode.SCRIPT_DATA : TokenizerMode.RAWTEXT;
      } else if (tagName === 'br') parts.push('\n');
    },
    onEndTag({ tagName }) {
      if (tagName === hidden) hidden = undefined;
      else if (!hidden && BLOCKS.has(tagName)) parts.push('\n');
    },
    onCharacter: text,
    onWhitespaceCharacter: text,
    onNullCharacter: text,
    onComment() {},
    onDoctype() {},
    onEof() {},
  });
  // The extraction contract preserves literal entity references such as &amp;.
  tokenizer.write(source.replaceAll('&', '&amp;'), true);
  return parts.join('').trim();
}
