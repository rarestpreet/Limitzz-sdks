/**
 * Bounded, fire-and-forget queue for outcome reports. Never blocks or throws into the request path: when full,
 * new reports are dropped (and counted). Up to `concurrency` reports are in flight at once.
 */
export class FeedbackQueue {
  private readonly items: Record<string, unknown>[] = [];
  private inFlight = 0;
  private idleWaiters: (() => void)[] = [];
  dropped = 0;
  failed = 0;

  constructor(
    private readonly send: (body: Record<string, unknown>) => Promise<void>,
    private readonly capacity: number,
    private readonly warn: (message: string) => void,
    private readonly concurrency = 4,
  ) {}

  push(body: Record<string, unknown>): void {
    if (this.items.length >= this.capacity) {
      this.dropped++;
      this.warn(`Limitzz: outcome report queue is full (${this.capacity}); dropping reports`);
      return;
    }
    this.items.push(body);
    this.pump();
  }

  /** Resolves when everything queued so far has been sent (or failed). */
  flush(): Promise<void> {
    if (this.items.length === 0 && this.inFlight === 0) return Promise.resolve();
    return new Promise((resolve) => this.idleWaiters.push(resolve));
  }

  private pump(): void {
    while (this.inFlight < this.concurrency && this.items.length > 0) {
      const body = this.items.shift()!;
      this.inFlight++;
      this.send(body)
        .catch(() => {
          this.failed++;
        })
        .finally(() => {
          this.inFlight--;
          if (this.items.length > 0) {
            this.pump();
          } else if (this.inFlight === 0) {
            const waiters = this.idleWaiters;
            this.idleWaiters = [];
            waiters.forEach((w) => w());
          }
        });
    }
  }
}
