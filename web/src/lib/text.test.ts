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
});
