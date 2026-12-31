const normalize = (value) => value.trim().toLowerCase().replace(/\s+/g, ' ');

function exactMatch(text, kind) {
  const escaped = text.replace(/[.*+?^$\x7b\x7d()|[\]\\]/g, '\\$&');
  if (kind === 'accountNumber') {
    // A dash can delimit a statement reference, or be part of a longer numeric reference.
    return new RegExp('(^|[^a-z0-9@._*•-]|(?:^|[^0-9x*•])-)' + escaped + '(?![a-z0-9@._*•]|-[0-9x*•])');
  }
  const identifier = kind === 'upi' ? escaped.replace('@', '\\s*@\\s*') : escaped;
  return new RegExp('(^|[^a-z0-9@._-])' + identifier + '(?=$|[^a-z0-9@._-])');
}

export function statementTransferClassifier(accounts, rules, sourceAccount, rememberedRules = []) {
  const source = String(sourceAccount);
  const accountsByIdentifier = new Map();
  for (const account of accounts) {
    for (const identifier of [...(account.upiIds ?? []), ...(account.accountNumbers ?? [])]) {
      const ids = accountsByIdentifier.get(identifier) ?? new Set();
      ids.add(String(account.id));
      accountsByIdentifier.set(identifier, ids);
    }
  }

  const saved = [...accountsByIdentifier].flatMap(([identifier, ids]) => {
    const otherIds = [...ids].filter((id) => id !== source);
    const kind = identifier.includes('@') ? 'upi' : 'accountNumber';
    return otherIds.length ? [{ match: exactMatch(identifier, kind), otherIds, sharedWithSource: ids.has(source) }] : [];
  });
  const temporary = rules.flatMap(({ text, account }) => {
    const id = String(account);
    const identifier = normalize(text);
    return account && id !== source && identifier.length >= 4 && !/^\d{1,7}$/.test(identifier)
      ? [{ match: exactMatch(identifier), otherIds: [id], sharedWithSource: false }] : [];
  });
  const remembered = rememberedRules.filter((rule) => rule.accountId != null).map((rule) => ({
    match: normalize(rule.matchText), otherIds: [String(rule.accountId)],
  }));
  const rememberedForSource = remembered.filter((rule) => rule.otherIds[0] === source);
  const matches = [...saved, ...temporary, ...remembered.filter((rule) => rule.otherIds[0] !== source).map((rule) => ({
    ...rule, sharedWithSource: rememberedForSource.some((other) => other.match === rule.match),
  }))];

  return (description) => {
    if (!sourceAccount) return 'cash';
    const details = normalize(description ?? '');
    const matchedAccounts = new Set();
    for (const { match, otherIds, sharedWithSource } of matches) {
      if (!(typeof match === 'string' ? details.includes(match) : match.test(details))) continue;
      if (sharedWithSource) return 'review';
      for (const id of otherIds) matchedAccounts.add(id);
    }
    if (matchedAccounts.size > 1) return 'review';
    return matchedAccounts.values().next().value ?? 'cash';
  };
}

export function statementCategoryMatcher(rules, categories) {
  const kinds = new Map(categories.map(({ id, type }) => [id, type]));
  const matches = rules.filter((rule) => kinds.has(rule.categoryId)).map(({ matchText, categoryId }) => ({
    text: normalize(matchText), categoryId, income: kinds.get(categoryId) === 'INCOME',
  }));
  return (description, amount) => {
    if (!Number(amount)) return [];
    const income = Number(amount) > 0;
    const details = normalize(description ?? '');
    return [...new Set(matches.filter((rule) => rule.income === income && details.includes(rule.text)).map(({ categoryId }) => categoryId))];
  };
}
