const money = new Intl.NumberFormat('en-IN', {
  style: 'currency', currency: 'INR', minimumFractionDigits: 2, maximumFractionDigits: 4,
});
const numbers = new Intl.NumberFormat('en-IN', { maximumFractionDigits: 6 });
const monthLong = new Intl.DateTimeFormat('en-IN', { month: 'long', year: 'numeric', timeZone: 'UTC' });
const monthShort = new Intl.DateTimeFormat('en-IN', { month: 'short', timeZone: 'UTC' });
const day = new Intl.DateTimeFormat('en-IN', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' });

export const inr = (value) => value === null || value === undefined ? '—' : money.format(value);
export const number = (value) => value === null || value === undefined ? '—' : numbers.format(value);
export const percent = (value) => value === null || value === undefined ? '—' : number(value) + '%';
export const monthLabel = (value) => monthLong.format(new Date(value.slice(0, 7) + '-01T00:00:00Z'));
export const shortMonth = (value) => monthShort.format(new Date(value.slice(0, 7) + '-01T00:00:00Z'));
export const dateLabel = (value) => value ? day.format(new Date(value + 'T00:00:00Z')) : '—';
export const today = () => new Date().toISOString().slice(0, 10);
export const thisMonth = () => today().slice(0, 7);

export function label(value) {
  const names = { INR: 'INR', MF: 'Mutual fund', SIP: 'SIP', NSE: 'NSE', BSE: 'BSE', GENERIC: 'Generic bank CSV', SAVINGS: 'Savings contribution' };
  return names[value] || (value || '').toLowerCase().replaceAll('_', ' ').replace(/^./, (letter) => letter.toUpperCase());
}
