import {observable, runInAction} from 'mobx';

export interface PlusRequest {
  onUnlocked?: () => void;
}

export const plusGate = observable(
  {request: null as PlusRequest | null},
  {request: observable.ref},
);

let returnFocusOnClose = false;

export const shouldReturnFocusOnClose = (): boolean => returnFocusOnClose;

export const isPlusAvailable = (): boolean => false;

export const isPlusUnlocked = (): boolean => true;

export const isStoreBuild = (): boolean => false;

export const PLUS_STORE_GATE_MARKER: string | null = null;

export const openPlus = (opts: PlusRequest = {}): void => {
  opts.onUnlocked?.();
};

export const dismissPlus = (): void => {
  const onUnlocked = plusGate.request?.onUnlocked;
  runInAction(() => {
    returnFocusOnClose = !onUnlocked;
    plusGate.request = null;
  });
  onUnlocked?.();
};
