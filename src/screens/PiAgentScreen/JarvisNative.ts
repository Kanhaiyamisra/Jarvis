import {NativeEventEmitter, NativeModules, Platform} from 'react-native';

import type {PiFileEntry, PiProject, PiRuntimeStatus} from './PiAgentTypes';

interface NativeJarvisPi {
  getRuntimeStatus(): Promise<PiRuntimeStatus>;
  ensureRuntime(): Promise<{
    ready: boolean;
    piCliPath: string;
    workspaceRoot: string;
    piConfigDir: string;
  }>;
  runWxSelfTest(): Promise<{exitCode: number; output: string; ok: boolean}>;
  startPiRpc(options: {
    projectDir: string;
    bridgeUrl: string;
    apiKey?: string;
    modelId: string;
    provider?: string;
    enableWeb?: boolean;
    offlineOnly?: boolean;
    extraProvidersJson?: string;
  }): Promise<{
    started: boolean;
    projectDir: string;
    provider: string;
    modelId: string;
  }>;
  sendPiRpc(jsonLine: string): Promise<boolean>;
  stopPiRpc(): Promise<boolean>;
  startTerminal(
    cwd: string | null,
    rows: number,
    cols: number,
  ): Promise<{started: boolean; pid: number; cwd: string}>;
  writeTerminal(data: string): Promise<boolean>;
  resizeTerminal(rows: number, cols: number): Promise<boolean>;
  stopTerminal(): Promise<boolean>;
  listProjects(): Promise<PiProject[]>;
  createProject(name: string): Promise<PiProject>;
  listDirectory(path: string, maxDepth: number): Promise<PiFileEntry[]>;
  readFile(path: string): Promise<string>;
  writeFile(path: string, content: string): Promise<boolean>;
  deleteEntry(path: string): Promise<boolean>;
  searchFiles(projectDir: string, query: string): Promise<string[]>;
  readConfigText(relPath: string): Promise<string>;
  writeConfigText(relPath: string, content: string): Promise<boolean>;
  listConfigEntries(
    subdir: string,
  ): Promise<Array<{name: string; isDirectory: boolean}>>;
  exportAndShare(
    filename: string,
    content: string,
    mimeType: string,
  ): Promise<string>;
}

interface NativeJarvisAssistant {
  isDefaultAssistant(): Promise<boolean>;
  isAssistantRoleAvailable(): Promise<boolean>;
  requestDefaultAssistant(): Promise<boolean>;
  openVoiceInputSettings(): Promise<boolean>;
  consumePendingAssistTrigger(): Promise<boolean>;
  startSpeechRecognition(languageTag: string | null): Promise<boolean>;
  stopSpeechRecognition(): Promise<boolean>;
}

export const jarvisPi: NativeJarvisPi | null =
  Platform.OS === 'android'
    ? (NativeModules.JarvisPiModule as NativeJarvisPi | undefined) ?? null
    : null;

export const jarvisAssistant: NativeJarvisAssistant | null =
  Platform.OS === 'android'
    ? (NativeModules.JarvisAssistantModule as NativeJarvisAssistant | undefined) ??
      null
    : null;

let cachedPiEmitter: NativeEventEmitter | null = null;
export function getJarvisPiEmitter(): NativeEventEmitter | null {
  if (Platform.OS !== 'android' || !NativeModules.JarvisPiModule) {
    return null;
  }
  if (!cachedPiEmitter) {
    cachedPiEmitter = new NativeEventEmitter(NativeModules.JarvisPiModule);
  }
  return cachedPiEmitter;
}

let cachedAssistantEmitter: NativeEventEmitter | null = null;
export function getJarvisAssistantEmitter(): NativeEventEmitter | null {
  if (Platform.OS !== 'android' || !NativeModules.JarvisAssistantModule) {
    return null;
  }
  if (!cachedAssistantEmitter) {
    cachedAssistantEmitter = new NativeEventEmitter(
      NativeModules.JarvisAssistantModule,
    );
  }
  return cachedAssistantEmitter;
}
