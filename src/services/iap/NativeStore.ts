import type {Binding} from './iapWire';
import type {
  PurchaseOutcome,
  StorePort,
  StoreProduct,
  StoreQuery,
  StoreTransaction,
} from './StorePort';

export const EARLIER_TRANSACTION_MS = 60_000;
export const PURCHASE_SETTLE_GRACE_MS = 5_000;

/**
 * Offline zero-billing StorePort stub for Jarvis.
 * All PocketPal Plus features are unlocked unconditionally in `services/plus/gate.ts`
 * without bundling Google Play Billing or `react-native-iap`.
 */
export class NativeStore implements StorePort {
  async init(): Promise<boolean> {
    return false;
  }

  async fetchProducts(_productIds: string[]): Promise<StoreProduct[]> {
    return [];
  }

  async storefront(): Promise<string | undefined> {
    return undefined;
  }

  async purchase(
    _productId: string,
    _binding: Binding | null,
  ): Promise<PurchaseOutcome> {
    return {kind: 'cancelled'};
  }

  async unfinished(): Promise<StoreTransaction[]> {
    return [];
  }

  async currentEntitlements(): Promise<StoreQuery> {
    return {ok: true, transactions: []};
  }

  async sync(): Promise<void> {}

  async finish(_tx: StoreTransaction): Promise<void> {}

  onTransaction(_listener: (tx: StoreTransaction) => void): () => void {
    return () => {};
  }
}
