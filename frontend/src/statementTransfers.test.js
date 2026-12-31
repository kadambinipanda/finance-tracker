import { describe, expect, it } from 'vitest';
import { statementCategoryMatcher, statementTransferClassifier } from './statementTransfers';

const accounts = [
  { id: 1, upiIds: ['main@bank', 'shared@bank'], accountNumbers: ['0000234500'] },
  { id: 2, upiIds: ['savings.primary@bank', 'savings@otherbank', 'shared@bank'], accountNumbers: ['0000123456', '****3456', 'xx5678'] },
  { id: 3, upiIds: ['wallet@bank'], accountNumbers: ['xx5678'] },
  { id: 4 },
];

describe('statement self-transfer suggestions', () => {
  it('matches saved IDs case-insensitively without partial matches', () => {
    const classify = statementTransferClassifier(accounts, [], 1);
    expect(classify('UPI/DR/SAVINGS.PRIMARY@BANK/')).toBe('2');
    expect(classify('UPI/CR/savings\n@otherbank/main@bank')).toBe('2');
    expect(classify('UPI/DR/friendsavings.primary@bank')).toBe('cash');
    expect(classify('UPI/DR/savingsXprimary@bank')).toBe('cash');
    expect(classify('UPI/DR/savings.primary@bank-other')).toBe('cash');
    expect(classify('UPI/CR/main@bank')).toBe('cash');
  });

  it('matches full and masked account numbers without using a partial number', () => {
    const classify = statementTransferClassifier(accounts, [], 1);
    expect(classify('NEFT-0000123456-BANK')).toBe('2');
    expect(classify('NEFT/A-C/****3456')).toBe('2');
    expect(classify('NEFT/A-C/3456')).toBe('cash');
    expect(classify('NEFT/A-C/000123456')).toBe('cash');
    expect(classify('NEFT/A-C/00001234560')).toBe('cash');
    expect(classify('NEFT/A-C/111-0000123456')).toBe('cash');
    expect(classify('NEFT/A-C/******3456')).toBe('cash');
    expect(classify('UPI/0000123456@bank')).toBe('cash');
    expect(classify('NEFT/A-C/0000234500')).toBe('cash');
    expect(classify('NEFT/A-C/XX5678')).toBe('review');
    expect(classify('NEFT/A-C/0000123456/wallet@bank')).toBe('review');
  });

  it('requires review when saved or one-time IDs point to different accounts', () => {
    const classify = statementTransferClassifier(accounts, [{ account: 4, text: 'XX6789' }], '1');
    expect(classify('UPI/DR/shared@bank')).toBe('review');
    expect(classify('savings.primary@bank / wallet@bank')).toBe('review');
    expect(classify('savings.primary@bank / XX6789')).toBe('review');
    expect(classify('savings.primary@bank / savings@otherbank')).toBe('2');
    expect(classify('Transfer to XX6789')).toBe('4');
  });

  it('waits for the statement account to be selected', () => {
    expect(statementTransferClassifier(accounts, [], '')('savings.primary@bank')).toBe('cash');
  });

  it('remembers literal statement text without requiring a full UPI ID', () => {
    const saved = [{ matchText: 'user@/UPI Payment/State Bank/', accountId: 2, categoryId: null }];
    const classify = statementTransferClassifier(accounts, [], 1, saved);
    expect(classify('UPI/USER@/UPI\nPayment/State Bank/999900000000')).toBe('2');
    expect(classify('UPI/user@/UPI Payment/Other Bank/999900000000')).toBe('cash');
    expect(statementTransferClassifier(accounts, [], 2, saved)('user@/UPI Payment/State Bank/')).toBe('cash');
    expect(statementTransferClassifier(accounts, [], 1, [...saved, { ...saved[0], accountId: 3 }])
      ('user@/UPI Payment/State Bank/')).toBe('review');
  });
});

describe('statement category rules', () => {
  it('combines matching rules for the same category and keeps distinct suggestions for review', () => {
    const suggest = statementCategoryMatcher([
      { matchText: 'example restaurant', categoryId: 4, accountId: null },
      { matchText: 'restaurant order', categoryId: 4, accountId: null },
      { matchText: 'example marketplace', categoryId: 5, accountId: null },
      { matchText: 'own account', categoryId: null, accountId: 2 },
    ], [{ id: 4, type: 'EXPENSE' }, { id: 5, type: 'EXPENSE' }]);
    expect(suggest('EXAMPLE\n RESTAURANT ORDER #1', '-25')).toEqual([4]);
    expect(suggest('example marketplace / example restaurant', '-25')).toEqual([4, 5]);
    expect(suggest('own account transfer', '-25')).toEqual([]);
  });

  it('matches income only on credits and keeps outgoing rules separate', () => {
    const suggest = statementCategoryMatcher([
      { matchText: 'acme payroll', categoryId: 1 },
      { matchText: 'acme payroll', categoryId: 2 },
      { matchText: 'bank interest', categoryId: 3 },
    ], [{ id: 1, type: 'INCOME' }, { id: 2, type: 'SAVINGS' }, { id: 3, type: 'INCOME' }]);
    expect(suggest('NEFT 1234 Acme\n PAYROLL', '1500')).toEqual([1]);
    expect(suggest('NEFT 1234 Acme\n PAYROLL', '-1500')).toEqual([2]);
    expect(suggest('Bank interest', '12')).toEqual([3]);
    expect(suggest('Bank interest', '-12')).toEqual([]);
  });
});
