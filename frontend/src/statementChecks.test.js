import { describe, expect, it } from 'vitest';
import { statementBalance, statementReversals } from './statementChecks';

describe('statement checks', () => {
  it('reconciles the original signed rows exactly to four decimal places', () => {
    const rows = [{ amount: '5.0011' }, { amount: '-1.0002' }];
    expect(statementBalance(rows, '1,000.00', '1004.0009')).toEqual({
      expected: 1004.0009, difference: 0, balanced: true, unreadable: 0,
    });
    expect(statementBalance([...rows, { issue: 'Invalid row' }], '1000', '1004.0009').balanced).toBe(false);
    expect(statementBalance(rows, '1000', '1000').difference).toBe(-4.0009);
  });

  it('pairs only unique matching reversals and recognizes a wrapped bank trace', () => {
    const debit = { number: 1, description: 'Payment/ICIeea1bb1ae2a91bbf70a6de 8328/', amount: '-25', date: '2026-01-01' };
    const credit = { number: 2, description: 'RVSL/ICIeea1bb1ae2a91bbf70a6de8328', amount: '25', date: '2026-01-02' };
    expect(statementReversals([debit, credit])).toEqual([[1, 2]]);
    expect(statementReversals([debit, { ...credit, amount: '26' }])).toEqual([]);
    expect(statementReversals([debit, credit, { ...credit, number: 3 }])).toEqual([]);
    expect(statementReversals([debit, { ...credit, description: credit.description.replace('RVSL', 'Payment') }])).toEqual([]);
  });
});
