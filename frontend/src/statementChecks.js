function units(value) {
  const match = /^(-?)(\d+)(?:\.(\d{1,4}))?$/.exec(String(value ?? '').trim().replaceAll(',', ''));
  if (!match) return null;
  return BigInt(match[2] + (match[3] ?? '').padEnd(4, '0')) * (match[1] ? -1n : 1n);
}

export function statementBalance(rows, opening, closing) {
  const start = units(opening);
  const end = units(closing);
  if (start === null || end === null) return null;
  const amounts = rows.map((row) => row.issue ? null : units(row.amount));
  const unreadable = amounts.filter((amount) => amount === null).length;
  const expected = start + amounts.reduce((sum, amount) => sum + (amount ?? 0n), 0n);
  return { expected: Number(expected) / 10000, difference: Number(end - expected) / 10000, balanced: !unreadable && expected === end, unreadable };
}

export function statementReversals(rows) {
  const entries = rows.flatMap((row) => {
    const amount = units(row.amount);
    const details = row.description ?? '';
    const trace = /(?:^|\/)(ici[0-9a-f]{20,})(?=\/|$)/i.exec(details.replace(/\s+/g, ''))?.[1];
    const reference = (trace ?? row.reference)?.trim().toLowerCase();
    return row.issue || !reference || amount === null ? [] : [{
      row, amount, reference, time: Date.parse(row.date), reversal: /\b(?:rvsl\w*|reversal|reversed|refund)\b/i.test(details),
    }];
  });
  const groups = new Map();
  for (const entry of entries) {
    const group = groups.get(entry.reference) ?? [];
    group.push(entry);
    groups.set(entry.reference, group);
  }
  return [...groups.values()].flatMap((matches) => {
    if (matches.length !== 2) return [];
    const credit = matches.find(({ amount, reversal }) => amount > 0n && reversal);
    const debit = matches.find(({ amount }) => amount < 0n);
    return credit && debit && credit.amount === -debit.amount && Math.abs(credit.time - debit.time) <= 7 * 86400000
      ? [[debit.row.number, credit.row.number]] : [];
  });
}
