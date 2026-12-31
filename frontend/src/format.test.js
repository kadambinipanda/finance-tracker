import { describe, expect, it } from 'vitest';
import { inr, label, monthLabel, percent } from './format';

describe('finance display', () => {
  it('formats INR with Indian grouping and preserves four decimal places', () => {
    expect(inr('1234567.1234')).toBe('₹12,34,567.1234');
    expect(inr('9007199254740.1234')).toBe('₹90,07,19,92,54,740.1234');
    expect(inr('0')).toBe('₹0.00');
  });

  it('shows absent valuations and percentages as unavailable', () => {
    expect(inr(null)).toBe('—');
    expect(percent(null)).toBe('—');
    expect(percent('37.34')).toBe('37.34%');
  });

  it('formats stable calendar month and status labels', () => {
    expect(monthLabel('2026-01')).toBe('January 2026');
    expect(label('NEAR_LIMIT')).toBe('Near limit');
  });
});
