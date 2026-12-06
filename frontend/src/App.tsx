import { useEffect, useRef, useState, type FormEvent } from 'react';
import {
  ApiError, currencies, currencyInfo, formatDecimal, lockQuote, request, submission, submit, userName,
  type Currency, type Quote, type Receipt, type Submission, type User, type Wallet,
} from './api';
import { Activity } from './Activity';

function message(error: unknown): string {
  return error instanceof Error ? error.message : 'The request could not be completed.';
}

export function App() {
  const [users, setUsers] = useState<User[]>([]);
  const [selectedUser, setSelectedUser] = useState('');
  const [sourceCurrency, setSourceCurrency] = useState<Currency>('USD');
  const [recipientId, setRecipientId] = useState('');
  const [targetCurrency, setTargetCurrency] = useState<Currency>('USD');
  const [historyWalletId, setHistoryWalletId] = useState('');
  const [amount, setAmount] = useState('');
  const [quote, setQuote] = useState<Quote>();
  const [now, setNow] = useState(Date.now);
  const [lastAttempt, setLastAttempt] = useState<Submission>();
  const [receipt, setReceipt] = useState<Receipt>();
  const [receiptMessage, setReceiptMessage] = useState('');
  const [feedback, setFeedback] = useState('');
  const [loadError, setLoadError] = useState('');
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState('');
  const [revision, setRevision] = useState(0);
  const [pendingDeposits, setPendingDeposits] = useState<Record<string, Submission>>({});
  const operationInProgress = useRef(false);

  useEffect(() => {
    const controller = new AbortController();
    request<User[]>('/users', { signal: controller.signal })
      .then((data) => { setUsers(data); setLoadError(''); })
      .catch((error: unknown) => { if (!controller.signal.aborted) setLoadError(message(error)); })
      .finally(() => { if (!controller.signal.aborted) setLoading(false); });
    return () => controller.abort();
  }, [revision]);

  useEffect(() => {
    if (!quote) return;
    const timer = window.setInterval(() => setNow(Date.now()), 100);
    return () => window.clearInterval(timer);
  }, [quote]);

  const user = users.find((item) => item.id === selectedUser) ?? users[0];
  const recipients = users.filter((item) => item.id !== user?.id);
  const recipient = recipients.find((item) => item.id === recipientId) ?? recipients[0];
  const source = user?.wallets.find((wallet) => wallet.currency === sourceCurrency);
  const target = recipient?.wallets.find((wallet) => wallet.currency === targetCurrency);
  const historyWallet = user?.wallets.find((wallet) => wallet.id === historyWalletId) ?? source;
  const needsFx = sourceCurrency !== targetCurrency;
  const quoteSeconds = quote ? Math.max(0, Math.ceil((Date.parse(quote.expiresAt) - now) / 1000)) : 0;
  const validAmount = /^\d{1,15}(\.\d{1,4})?$/.test(amount) && /[1-9]/.test(amount);

  async function run(action: string, work: () => Promise<void>, onError?: (error: unknown) => void) {
    if (operationInProgress.current) return;
    operationInProgress.current = true;
    setBusy(action);
    setFeedback('');
    try {
      await work();
    } catch (error) {
      setFeedback(message(error));
      onError?.(error);
    } finally {
      operationInProgress.current = false;
      setBusy('');
    }
  }

  function changeSource(currency: Currency) {
    setSourceCurrency(currency);
    setTargetCurrency(currency);
    setQuote(undefined);
  }

  function deposit(wallet: Wallet) {
    const attempt = pendingDeposits[wallet.id] ?? submission(`/wallets/${wallet.id}/deposit`, { amount: '500.0000' });
    const clearPending = () => setPendingDeposits((previous) => {
      const next = { ...previous };
      delete next[wallet.id];
      return next;
    });
    void run(wallet.id, async () => {
      await submit(attempt);
      clearPending();
      setHistoryWalletId(wallet.id);
      setRevision((value) => value + 1);
    }, (error) => {
      if (error instanceof ApiError && error.status < 500) {
        clearPending();
      } else {
        setPendingDeposits((previous) => ({ ...previous, [wallet.id]: attempt }));
      }
    });
  }

  function getQuote() {
    void run('quote', async () => {
      const locked = await lockQuote(sourceCurrency, targetCurrency);
      setNow(Date.now());
      setQuote(locked);
    });
  }

  function executeTransfer(attempt: Submission, replay = false) {
    void run('transfer', async () => {
      setLastAttempt(attempt);
      if (!replay) {
        setReceipt(undefined);
        setReceiptMessage('');
      }
      const result = await submit(attempt);
      setReceipt(result);
      setReceiptMessage(replay ? 'Replay returned the saved receipt.' : 'Transfer completed.');
      setRevision((value) => value + 1);
    });
  }

  function sendTransfer(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!source || !target || !validAmount) return;
    if (needsFx && (!quote || Date.parse(quote.expiresAt) <= Date.now())) {
      setFeedback('Lock a current FX rate to send this transfer.');
      return;
    }
    setHistoryWalletId(source.id);
    executeTransfer(submission('/transfers', {
      sourceWalletId: source.id,
      targetWalletId: target.id,
      amount,
      ...(needsFx && quote ? { quoteId: quote.quoteId } : {}),
    }));
  }

  return (
    <>
      <header className="masthead">
        <div className="page-width flex items-center justify-between gap-4 py-4">
          <a className="brand" href="./" aria-label="AtomicLedger home">
            AtomicLedger
          </a>
          {user && (
            <label className="user-switch flex items-center gap-3">
              <span>View as</span>
              <select value={user.id} disabled={Boolean(busy)} onChange={(event) => {
                setSelectedUser(event.target.value);
                setRecipientId('');
                setHistoryWalletId('');
                changeSource('USD');
              }}>
                {users.map((item) => <option key={item.id} value={item.id}>{userName(item)}</option>)}
              </select>
            </label>
          )}
        </div>
      </header>

      <main className="page-width grid gap-7 py-8 sm:py-10">
        <div>
          <h1>Wallet overview</h1>
          {user && <p className="mt-1 text-slate-600">Balances and activity for {userName(user)}</p>}
        </div>
        {loading && <p role="status">Loading wallets…</p>}
        {loadError && (
          <div className="feedback" role="alert">
            Could not load wallets. {loadError}{' '}
            <button className="text-button" onClick={() => setRevision((value) => value + 1)}>Try again</button>
          </div>
        )}
        {!loading && !loadError && !user && <p>No users are available.</p>}

        {user && <>
          <section aria-label="Currency wallets" className="grid grid-cols-1 gap-4 min-[440px]:grid-cols-2 lg:grid-cols-4">
            {currencies.map((currency) => {
              const wallet = user.wallets.find((item) => item.currency === currency);
              if (!wallet) return null;
              const info = currencyInfo[currency];
              return (
                <article className="wallet-card" key={wallet.id}>
                  <div className="flex items-center gap-3">
                    <span className={`currency-icon currency-${currency.toLowerCase()}`} aria-hidden="true">{info.symbol}</span>
                    <div><h2>{currency}</h2><p>{info.name}</p></div>
                  </div>
                  <div className="wallet-balance" title={`${currency} ${wallet.balance}`}>{info.symbol}{formatDecimal(wallet.balance)}</div>
                  <button className="button secondary w-full" disabled={Boolean(busy)} onClick={() => deposit(wallet)}>
                    {busy === wallet.id ? 'Depositing…' : pendingDeposits[wallet.id] ? 'Retry deposit' : `+ Deposit ${info.symbol}500`}
                  </button>
                </article>
              );
            })}
          </section>

          {feedback && <div className="feedback" role="alert">{feedback}</div>}

          <section className="panel" aria-labelledby="transfer-title">
            <div className="panel-heading">
              <h2 id="transfer-title">Send a transfer</h2>
            </div>
            <form className="panel-body grid gap-5" onSubmit={sendTransfer}>
              <fieldset disabled={Boolean(busy)} className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
                <label className="field">Source wallet
                  <select value={sourceCurrency} onChange={(event) => changeSource(event.target.value as Currency)}>
                    {user.wallets.map((wallet) => <option key={wallet.id} value={wallet.currency}>{wallet.currency}</option>)}
                  </select>
                </label>
                <label className="field">Recipient
                  <select value={recipient?.id ?? ''} onChange={(event) => {
                    setRecipientId(event.target.value);
                    setQuote(undefined);
                  }}>
                    {!recipient && <option value="">No recipients</option>}
                    {recipients.map((item) => <option key={item.id} value={item.id}>{userName(item)}</option>)}
                  </select>
                </label>
                <label className="field">Target currency
                  <select value={targetCurrency} onChange={(event) => {
                    setTargetCurrency(event.target.value as Currency);
                    setQuote(undefined);
                  }}>
                    {currencies.map((currency) => <option key={currency} value={currency}>{currency}</option>)}
                  </select>
                </label>
                <label className="field">Amount ({sourceCurrency})
                  <input inputMode="decimal" placeholder="0.0000" value={amount} maxLength={20}
                    onChange={(event) => setAmount(event.target.value)} aria-invalid={Boolean(amount && !validAmount)}
                    aria-describedby={amount && !validAmount ? 'amount-error' : undefined} />
                </label>
              </fieldset>
              {amount && !validAmount && <p id="amount-error" className="text-sm text-red-800">Enter a positive amount with up to four decimal places.</p>}
              {needsFx && (
                <div className="quote-box flex flex-wrap items-center justify-between gap-3">
                  <div>
                    <div className="font-semibold">{sourceCurrency} → {targetCurrency}</div>
                    <p className="text-sm text-slate-700" aria-live="polite">
                      {quote && quoteSeconds > 0
                        ? `1 ${sourceCurrency} = ${quote.rate} ${targetCurrency}`
                        : quote ? 'FX quote expired.' : 'Lock the rate before sending.'}
                    </p>
                  </div>
                  <div className="flex flex-wrap items-center gap-3">
                    {quoteSeconds > 0 && <span className="timer" aria-label="Seconds remaining">{quoteSeconds}s</span>}
                    <button className="button secondary" type="button" onClick={getQuote} disabled={Boolean(busy || !target)}>
                      {busy === 'quote' ? 'Locking…' : 'Lock FX Rate (15s)'}
                    </button>
                  </div>
                </div>
              )}
              <div className="flex items-center justify-end">
                <button className="button primary" disabled={Boolean(busy || !source || !target || !validAmount || (needsFx && !quoteSeconds))}>
                  {busy === 'transfer' ? 'Submitting…' : 'Send Transfer'}
                </button>
              </div>
            </form>

            {lastAttempt && (
              <div className="receipt flex flex-wrap items-center justify-between gap-4">
                <div role="status">
                  <div className="font-semibold">{receipt ? receiptMessage : 'Last transfer attempt'}</div>
                  <p className="receipt-id">{receipt?.transactionId ?? `Key ${lastAttempt.key}`}</p>
                </div>
                <button className="button secondary" disabled={Boolean(busy)} onClick={() => executeTransfer(lastAttempt, true)}>
                  Simulate Network Retry (Replay Same Key)
                </button>
              </div>
            )}
          </section>

          <Activity wallet={historyWallet} wallets={user.wallets} revision={revision} onWalletChange={setHistoryWalletId} />
        </>}
      </main>
    </>
  );
}
