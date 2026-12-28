import { describe, expect, it } from 'vitest';
import { coverPruefen } from './coverPruefen';

describe('coverPruefen', () => {
  it('heicAbgelehnt', () => {
    expect(coverPruefen(new File([new Uint8Array(10)], 'IMG_1.heic', { type: 'image/heic' }))).toBe(
      'Nur JPEG, PNG oder WebP',
    );
    // Umbenanntes SVG mit passendem Typ würde erst der Server ablehnen; ein SVG mit SVG-Typ schon hier.
    expect(coverPruefen(new File(['<svg/>'], 'cover.svg', { type: 'image/svg+xml' }))).toBe('Nur JPEG, PNG oder WebP');
    // Ohne Typ zählt die Endung.
    expect(coverPruefen(new File([new Uint8Array(10)], 'cover.heic', { type: '' }))).toBe('Nur JPEG, PNG oder WebP');
  });

  it('elfMbAbgelehnt', () => {
    const elf = new File([new Uint8Array(11 * 1024 * 1024)], 'gross.jpg', { type: 'image/jpeg' });
    expect(coverPruefen(elf)).toBe('Cover zu gross (höchstens 10 MB)');
    // Genau 10 MiB geht noch (wie MAX_COVER_BYTES am Server), ein Byte mehr nicht.
    expect(coverPruefen(new File([new Uint8Array(10 * 1024 * 1024)], 'a.jpg', { type: 'image/jpeg' }))).toBeNull();
    expect(coverPruefen(new File([new Uint8Array(10 * 1024 * 1024 + 1)], 'a.jpg', { type: 'image/jpeg' }))).toBe(
      'Cover zu gross (höchstens 10 MB)',
    );
  });

  it('pngOk', () => {
    expect(coverPruefen(new File([new Uint8Array(100)], 'cover.png', { type: 'image/png' }))).toBeNull();
    expect(coverPruefen(new File([new Uint8Array(100)], 'cover.webp', { type: 'image/webp' }))).toBeNull();
    expect(coverPruefen(new File([new Uint8Array(100)], 'Cover.JPEG', { type: '' }))).toBeNull();
  });
});
