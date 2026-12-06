import { useEffect, useState } from 'react';
import { formatDecimal, request, type LedgerEntry, type OutboxEvent, type Wallet } from './api';

type Feed = 'ledger' | 'outbox';

function useFeed<T>(path: string | null, revision: number, poll: boolean) {
  const [snapshot, setSnapshot] = useState<{ path: string; data: T[]; error?: string }>();

  useEffect(() => {
    if (!path) return;
    const endpoint = path;
    const controller = new AbortController();
    let timer: number | undefined;
    async function refresh() {
      try {
        const data = await request<T[]>(endpoint, { signal: controller.signal });
        if (!controller.signal.aborted) setSnapshot({ path: endpoint, data });
      } catch (error) {
        if (!controller.signal.aborted) {
          const detail = error instanceof Error ? error.message : 'Activity is unavailable.';
          setSnapshot((previous) => ({ path: endpoint, data: previous?.path === endpoint ? previous.data : [], error: detail }));
        }
      } finally {
        if (poll && !controller.signal.aborted) timer = window.setTimeout(refresh, 3000);
      }
    }
    void refresh();
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [path, revision, poll]);

  return path && snapshot?.path === path ? snapshot : undefined;
}

const timestamp = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' });

function Time({ value }: { value: string }) {
  return <time dateTime={value} title={value}>{timestamp.format(new Date(value))}</time>;
}

export function Activity({ wallet, wallets, revision, onWalletChange }: {
  wallet?: Wallet;
  wallets: Wallet[];
  revision: number;
  onWalletChange: (id: string) => void;
}) {
  const [feed, setFeed] = useState<Feed>('ledger');
  const ledger = useFeed<LedgerEntry>(feed === 'ledger' && wallet ? `/wallets/${wallet.id}/ledger` : null, revision, false);
  const outbox = useFeed<OutboxEvent>(feed === 'outbox' ? '/outbox' : null, revision, true);
  const active = feed === 'ledger' ? ledger : outbox;

  return (
    <section className="panel" aria-labelledby="activity-title">
      <div className="panel-heading flex flex-wrap items-center justify-between gap-3">
        <h2 id="activity-title">Activity</h2>
        {feed === 'ledger' && wallet && (
          <label className="user-switch flex items-center gap-3">
            <span>Wallet</span>
            <select value={wallet.id} onChange={(event) => onWalletChange(event.target.value)}>
              {wallets.map((item) => <option key={item.id} value={item.id}>{item.currency}</option>)}
            </select>
          </label>
        )}
      </div>
      <div className="feed-tabs flex gap-5" aria-label="Activity view">
        <button aria-pressed={feed === 'ledger'} onClick={() => setFeed('ledger')}>Ledger Entries</button>
        <button aria-pressed={feed === 'outbox'} onClick={() => setFeed('outbox')}>Outbox Events</button>
      </div>
      {active?.error && <p className="table-state text-red-800" role="alert">{active.error}</p>}
      {!active && <p className="table-state" role="status">{feed === 'ledger' && !wallet ? 'Select a wallet.' : 'Loading activity…'}</p>}
      {active?.data.length === 0 && !active.error && (
        <p className="table-state">{feed === 'ledger' ? 'No ledger entries for this wallet.' : 'No outbox events yet.'}</p>
      )}
      {feed === 'ledger' && Boolean(ledger?.data.length) && (
        <div className="table-scroll" tabIndex={0} role="region" aria-label="Ledger entries table">
          <table>
            <thead><tr><th scope="col">Timestamp</th><th scope="col">Transaction ID</th><th scope="col">Entry</th>
              <th scope="col" className="numeric">Amount ({wallet?.currency})</th>
              <th scope="col" className="numeric">Balance after</th></tr></thead>
            <tbody>{ledger?.data.map((entry) => (
              <tr key={entry.id}>
                <td><Time value={entry.createdAt} /></td>
                <td className="identifier">{entry.transactionId}</td>
                <td><span className={`badge ${entry.entryType.toLowerCase()}`}>{entry.entryType}</span></td>
                <td className="numeric">{entry.entryType === 'DEBIT' ? '−' : '+'}{formatDecimal(entry.amount)}</td>
                <td className="numeric">{formatDecimal(entry.balanceAfter)}</td>
              </tr>
            ))}</tbody>
          </table>
        </div>
      )}
      {feed === 'outbox' && Boolean(outbox?.data.length) && (
        <div className="table-scroll" tabIndex={0} role="region" aria-label="Outbox events table">
          <table>
            <thead><tr><th scope="col">Timestamp</th><th scope="col">Event</th>
              <th scope="col">Transaction ID</th><th scope="col">Webhook status</th></tr></thead>
            <tbody>{outbox?.data.map((event) => (
              <tr key={event.id}>
                <td><Time value={event.createdAt} /></td>
                <td>{event.eventType}</td>
                <td className="identifier">{event.aggregateId}</td>
                <td><span className={`badge ${event.published ? 'credit' : 'pending'}`}>
                  {event.published ? 'Published · true' : 'Pending · false'}
                </span></td>
              </tr>
            ))}</tbody>
          </table>
        </div>
      )}
    </section>
  );
}
