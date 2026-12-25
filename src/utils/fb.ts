/**
 * Offline no-op Firebase App Check shim for Jarvis.
 * Jarvis builds and runs without `google-services.json` or Firebase native modules.
 */
export const initializeAppCheck = async (): Promise<void> => {
  // No-op in standalone offline Jarvis builds.
};

export const getAppCheckToken = async (): Promise<string | null> => {
  return null;
};
