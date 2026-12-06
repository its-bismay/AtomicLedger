export const currencies = ['USD', 'EUR', 'GBP', 'INR'] as const;
export type Currency = typeof currencies[number];

export const currencyInfo: Record<Currency, { name: string; symbol: string }> = {
  USD: { name: 'US Dollar', symbol: '$' },
  EUR: { name: 'Euro', symbol: '€' },
  GBP: { name: 'British Pound', symbol: '£' },
  INR: { name: 'Indian Rupee', symbol: '₹' },
};

export type Wallet = { id: string; currency: Currency; balance: string };
export type User = { id: string; username: string; email: string; wallets: Wallet[] };
export type Quote = { quoteId: string; rate: string; expiresAt: string };

export type Receipt = {
  transactionId: string;
  type: 'DEPOSIT' | 'P2P_TRANSFER' | 'FX_TRANSFER';
  status: 'COMPLETED';
  sourceAmount: string | null;
  targetAmount: string;
  fxRate: string | null;
};

export type LedgerEntry = {
  id: string;
  transactionId: string;
  entryType: 'DEBIT' | 'CREDIT';
  amount: string;
  balanceAfter: string;
  createdAt: string;
};

export type OutboxEvent = {
  id: string;
  aggregateId: string;
  eventType: string;
  published: boolean;
  createdAt: string;
};

export type Submission = { key: string; path: string; body: string };

export function submission(path: string, body: unknown): Submission {
  return { key: crypto.randomUUID(), path, body: JSON.stringify(body) };
}

export function submit(attempt: Submission): Promise<Receipt> {
  return request(attempt.path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': attempt.key },
    body: attempt.body,
  });
}

export function lockQuote(sourceCurrency: Currency, targetCurrency: Currency): Promise<Quote> {
  return request('/fx/quotes', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ sourceCurrency, targetCurrency }),
  });
}

export class ApiError extends Error {
  constructor(message: string, readonly status: number) {
    super(message);
  }
}

export async function request<T>(path: string, options?: RequestInit): Promise<T> {
  const response = await fetch('/api/v1' + path, options);
  if (!response.ok) {
    const problem = await response.json().catch(() => null);
    throw new ApiError(problem?.detail ?? `Request failed (${response.status}).`, response.status);
  }
  return response.json() as Promise<T>;
}

export function formatDecimal(value: string): string {
  const [whole, fraction = ''] = value.split('.');
  return whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + '.' + fraction.padEnd(4, '0');
}

export function userName(user: User): string {
  return user.username.charAt(0).toUpperCase() + user.username.slice(1);
}
