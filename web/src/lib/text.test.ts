import { describe, expect, it } from 'vitest';
import { ohneHtml } from './text';

describe('text', () => {
  it('ohneHtml', () => {
    expect(ohneHtml('<p>Ein <b>kühnes</b> Buch.</p>')).toBe('Ein kühnes Buch.');
    expect(ohneHtml('Kafka &amp; Söhne')).toBe('Kafka & Söhne');
    // Kein Element überlebt, auch kein Bild mit Skript-Handler.
    expect(ohneHtml('<img src=x onerror="alert(1)">Text')).toBe('Text');
    expect(ohneHtml('  nur Text  ')).toBe('nur Text');
    expect(ohneHtml('')).toBe('');
  });

  it('ohneHtmlOhneSkriptUndStil', () => {
    // Inhalt von script/style ist kein Text der Beschreibung.
    expect(ohneHtml('Vor<script>alert("x")</script>nach')).toBe('Vornach');
    expect(ohneHtml('<style>p { color: red }</style><p>Ein Buch.</p>')).toBe('Ein Buch.');
    expect(ohneHtml('<SCRIPT type="text/javascript">var a = 1;</SCRIPT>Text<noscript>kein JS</noscript>')).toBe('Text');
    expect(ohneHtml('<template><b>versteckt</b></template>sichtbar')).toBe('sichtbar');
  });
});
