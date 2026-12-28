import { describe, expect, it } from 'vitest';
import { bereinigterTitel, siehtWieDateinameAus } from './dateiname';

describe('dateiname', () => {
  it('erkenntDateinamen', () => {
    expect(siehtWieDateinameAus('Kafka_Der_Process')).toBe(true);
    expect(siehtWieDateinameAus('Der Process.epub')).toBe(true);
    expect(siehtWieDateinameAus('BUCH.PDF')).toBe(true);
    expect(siehtWieDateinameAus('Kafka-Der-Process')).toBe(true);
  });
  it('lässtEchteTitelStehen', () => {
    expect(siehtWieDateinameAus('Der Process')).toBe(false);
    expect(siehtWieDateinameAus('Jean-Paul')).toBe(false);
    expect(siehtWieDateinameAus('Jede_ Frau')).toBe(false);
  });
  it('bereinigt', () => {
    expect(bereinigterTitel('Kafka_Der__Process.epub')).toBe('Kafka Der Process');
    expect(bereinigterTitel('  Die_Stadt.PDF ')).toBe('Die Stadt');
    expect(bereinigterTitel('Der Process')).toBe('Der Process');
  });
});
