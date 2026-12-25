import React, {useCallback, useEffect, useRef, useState} from 'react';
import {
  Alert,
  FlatList,
  KeyboardAvoidingView,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  TextInput,
  View,
} from 'react-native';
import {observer} from 'mobx-react';
import {
  ActivityIndicator,
  Button,
  Chip,
  Divider,
  IconButton,
  Surface,
  Switch,
  Text,
} from 'react-native-paper';
import {useSafeAreaInsets} from 'react-native-safe-area-context';
import {useNavigation} from '@react-navigation/native';

import {useTheme} from '../../hooks';
import {localApiServerStore, modelStore} from '../../store';
import {ROUTES} from '../../utils/navigationConstants';
import {
  getJarvisPiEmitter,
  jarvisAssistant,
  jarvisPi,
} from './JarvisNative';
import {
  PI_SLASH_COMMANDS,
  type PiChatEntry,
  type PiFileEntry,
  type PiProject,
  type PiRuntimeStatus,
  type PiTab,
} from './PiAgentTypes';
import {
  exportSessionToHtml,
  parsePiRpcLine,
  stripAnsi,
} from './piRpcParser';

const DEFAULT_MODEL_FALLBACK_TEXT =
  'Load a local GGUF model in Jarvis to power Pi Agent with PocketPal\'s active in-process llama.rn engine — zero duplicate RAM usage.';

export const PiAgentScreen: React.FC = observer(() => {
  const theme = useTheme();
  const insets = useSafeAreaInsets();
  const navigation = useNavigation<any>();

  const [tab, setTab] = useState<PiTab>('agent');
  const [runtime, setRuntime] = useState<PiRuntimeStatus | null>(null);
  const [projects, setProjects] = useState<PiProject[]>([]);
  const [activeProject, setActiveProject] = useState<PiProject | null>(null);
  const [newProjectName, setNewProjectName] = useState('');

  // Bridge & Pi RPC state
  const [rpcState, setRpcState] = useState<
    'stopped' | 'starting' | 'running' | 'error'
  >('stopped');
  const [rpcError, setRpcError] = useState<string | null>(null);
  const [bridgeUrl, setBridgeUrl] = useState<string | null>(null);
  const [autoApprove, setAutoApprove] = useState(true);
  const [enableWeb, setEnableWeb] = useState(true);
  const [offlineOnly, setOfflineOnly] = useState(false);
  const [externalProvider, setExternalProvider] = useState('jarvis-local');
  const [externalModelId, setExternalModelId] = useState('');
  const [isBusy, setIsBusy] = useState(false);
  const [compacting, setCompacting] = useState(false);

  // Agent stream
  const [entries, setEntries] = useState<PiChatEntry[]>([]);
  const [promptText, setPromptText] = useState('');
  const [showSlashMenu, setShowSlashMenu] = useState(false);
  const [fileMatches, setFileMatches] = useState<string[]>([]);
  const [showFilePicker, setShowFilePicker] = useState(false);
  const [pendingApproval, setPendingApproval] = useState<{
    id: string;
    name: string;
    args: string;
  } | null>(null);
  const chatListRef = useRef<FlatList<PiChatEntry>>(null);

  // Files tab
  const [files, setFiles] = useState<PiFileEntry[]>([]);
  const [selectedFilePath, setSelectedFilePath] = useState<string | null>(null);
  const [selectedFileContent, setSelectedFileContent] = useState('');
  const [fileDirty, setFileDirty] = useState(false);

  // Terminal tab
  const [termOutput, setTermOutput] = useState(
    'Jarvis W^X-safe BusyBox PTY ready.\nCommands: ls, pwd, node -v, pi --version, git --version, rg --version\n',
  );
  const [termInput, setTermInput] = useState('');
  const [termRunning, setTermRunning] = useState(false);
  const termScrollRef = useRef<React.ElementRef<typeof ScrollView>>(null);

  // Config tab
  const [agentsMd, setAgentsMd] = useState('');
  const [modelsJson, setModelsJson] = useState('');
  const [skillsList, setSkillsList] = useState<string[]>([]);
  const [promptsList, setPromptsList] = useState<string[]>([]);
  const [extensionsList, setExtensionsList] = useState<string[]>([]);
  const [wxTestOutput, setWxTestOutput] = useState<string | null>(null);
  const [isDefaultAssistant, setIsDefaultAssistant] = useState(false);
  const [loadingLocalModel, setLoadingLocalModel] = useState(false);

  const activeLocalModel = modelStore.activeModel;
  const modelLoaded = Boolean(modelStore.context && modelStore.activeModelId);
  const downloadedModels = modelStore.models.filter(m => m.isDownloaded);

  const appendSystem = useCallback((text: string, error = false) => {
    setEntries(prev => [
      ...prev,
      {
        id: `sys_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
        role: 'system',
        text,
        timestamp: Date.now(),
        error,
      },
    ]);
  }, []);

  const refreshStatusAndProjects = useCallback(async () => {
    if (!jarvisPi) {
      return;
    }
    try {
      const [st, projs] = await Promise.all([
        jarvisPi.getRuntimeStatus(),
        jarvisPi.listProjects(),
      ]);
      setRuntime(st);
      setProjects(projs);
      if (projs.length > 0 && !activeProject) {
        setActiveProject(projs[0]);
      }
      setRpcState(st.rpcRunning ? 'running' : 'stopped');
      setTermRunning(st.terminalRunning);
    } catch (e) {
      setRpcError(e instanceof Error ? e.message : String(e));
    }
    if (jarvisAssistant) {
      try {
        setIsDefaultAssistant(await jarvisAssistant.isDefaultAssistant());
      } catch {
        // ignore
      }
    }
  }, [activeProject]);

  useEffect(() => {
    refreshStatusAndProjects();
  }, [refreshStatusAndProjects]);

  // Subscribe to Pi RPC & PTY events
  useEffect(() => {
    const emitter = getJarvisPiEmitter();
    if (!emitter) {
      return;
    }
    const rpcSub = emitter.addListener(
      'JarvisPiRpcEvent',
      (evt: {line?: string}) => {
        if (!evt.line) {
          return;
        }
        const parsed = parsePiRpcLine(evt.line);
        if (!parsed) {
          return;
        }
        switch (parsed.kind) {
          case 'agent_start':
            setIsBusy(true);
            break;
          case 'agent_end':
            setIsBusy(false);
            setEntries(prev =>
              prev.map(e => (e.streaming ? {...e, streaming: false} : e)),
            );
            break;
          case 'compaction_start':
            setCompacting(true);
            appendSystem('Compacting Pi context...');
            break;
          case 'compaction_end':
            setCompacting(false);
            appendSystem(
              parsed.summary
                ? `Context compacted: ${parsed.summary}`
                : 'Context compaction complete.',
            );
            break;
          case 'message_start':
            if (parsed.role === 'assistant') {
              setEntries(prev => [
                ...prev,
                {
                  id: `asst_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
                  role: 'assistant',
                  text: '',
                  thinking: '',
                  timestamp: Date.now(),
                  streaming: true,
                },
              ]);
            }
            break;
          case 'text_delta':
            setEntries(prev => {
              const next = [...prev];
              const last = next[next.length - 1];
              if (last && last.role === 'assistant' && last.streaming) {
                next[next.length - 1] = {
                  ...last,
                  text: last.text + parsed.delta,
                };
              } else {
                next.push({
                  id: `asst_${Date.now()}`,
                  role: 'assistant',
                  text: parsed.delta,
                  timestamp: Date.now(),
                  streaming: true,
                });
              }
              return next;
            });
            break;
          case 'thinking_delta':
            setEntries(prev => {
              const next = [...prev];
              const last = next[next.length - 1];
              if (last && last.role === 'assistant' && last.streaming) {
                next[next.length - 1] = {
                  ...last,
                  thinking: (last.thinking ?? '') + parsed.delta,
                };
              }
              return next;
            });
            break;
          case 'message_end':
            setEntries(prev => {
              const next = [...prev];
              const idx = next.findIndex(
                e => e.role === 'assistant' && e.streaming,
              );
              if (idx >= 0) {
                next[idx] = {
                  ...next[idx],
                  text: next[idx].text || parsed.text || parsed.errorMessage || '',
                  streaming: false,
                  error: Boolean(parsed.errorMessage),
                };
              } else if (parsed.errorMessage) {
                next.push({
                  id: `err_${Date.now()}`,
                  role: 'system',
                  text: parsed.errorMessage,
                  timestamp: Date.now(),
                  error: true,
                });
              }
              return next;
            });
            break;
          case 'tool_start': {
            const toolEntry: PiChatEntry = {
              id: `tool_${parsed.toolCallId}`,
              role: 'tool',
              text: `${parsed.toolName}`,
              timestamp: Date.now(),
              tool: {
                id: parsed.toolCallId,
                name: parsed.toolName,
                args: parsed.args,
                status: 'running',
                startedAt: Date.now(),
              },
            };
            setEntries(prev => [...prev, toolEntry]);
            if (!autoApprove) {
              setPendingApproval({
                id: parsed.toolCallId,
                name: parsed.toolName,
                args: JSON.stringify(parsed.args, null, 2),
              });
            }
            break;
          }
          case 'tool_update':
            setEntries(prev =>
              prev.map(e =>
                e.tool?.id === parsed.toolCallId
                  ? {
                      ...e,
                      tool: {
                        ...e.tool,
                        output: parsed.output,
                      },
                    }
                  : e,
              ),
            );
            break;
          case 'tool_end':
            setEntries(prev =>
              prev.map(e =>
                e.tool?.id === parsed.toolCallId
                  ? {
                      ...e,
                      tool: {
                        ...e.tool,
                        status: parsed.isError ? 'error' : 'completed',
                        output: parsed.output,
                        diff: parsed.diff,
                        endedAt: Date.now(),
                      },
                    }
                  : e,
              ),
            );
            if (activeProject && tab === 'files') {
              jarvisPi
                ?.listDirectory(activeProject.path, 3)
                .then(setFiles)
                .catch(() => {});
            }
            break;
          case 'response':
            if (!parsed.success && parsed.error) {
              appendSystem(
                `Pi RPC error${parsed.command ? ` (${parsed.command})` : ''}: ${parsed.error}`,
                true,
              );
            } else if (parsed.data && parsed.command === 'get_state') {
              appendSystem(
                `Pi state: ${JSON.stringify(parsed.data).slice(0, 220)}`,
              );
            }
            break;
          default:
            break;
        }
      },
    );

    const errSub = emitter.addListener(
      'JarvisPiRpcStderr',
      (evt: {line?: string}) => {
        if (evt.line && /error|fail|exception/i.test(evt.line)) {
          setRpcError(evt.line);
        }
      },
    );

    const exitSub = emitter.addListener(
      'JarvisPiRpcExit',
      (evt: {exitCode?: number; stderrTail?: string}) => {
        setIsBusy(false);
        setRpcState('stopped');
        if (evt.exitCode && evt.exitCode !== 0) {
          const msg = `Pi exited (code ${evt.exitCode})${evt.stderrTail ? `:\n${evt.stderrTail.slice(-400)}` : ''}`;
          setRpcError(msg);
          appendSystem(msg, true);
        }
      },
    );

    const termDataSub = emitter.addListener(
      'JarvisTerminalData',
      (evt: {data?: string}) => {
        if (!evt.data) {
          return;
        }
        const clean = stripAnsi(evt.data);
        setTermOutput(prev => (prev + clean).slice(-30000));
        setTimeout(() => termScrollRef.current?.scrollToEnd({animated: false}), 40);
      },
    );

    const termExitSub = emitter.addListener(
      'JarvisTerminalExit',
      (evt: {exitCode?: number}) => {
        setTermRunning(false);
        setTermOutput(prev => `${prev}\n[Session exited: ${evt.exitCode ?? 0}]\n`);
      },
    );

    return () => {
      rpcSub.remove();
      errSub.remove();
      exitSub.remove();
      termDataSub.remove();
      termExitSub.remove();
    };
  }, [activeProject, appendSystem, autoApprove, tab]);

  const loadFiles = useCallback(async (project: PiProject) => {
    if (!jarvisPi) {
      return;
    }
    try {
      const list = await jarvisPi.listDirectory(project.path, 3);
      setFiles(list);
    } catch (e) {
      Alert.alert('File list error', e instanceof Error ? e.message : String(e));
    }
  }, []);

  const loadConfig = useCallback(async () => {
    if (!jarvisPi) {
      return;
    }
    try {
      const [am, mj, skills, prompts, exts] = await Promise.all([
        jarvisPi.readConfigText('AGENTS.md'),
        jarvisPi.readConfigText('models.json'),
        jarvisPi.listConfigEntries('skills'),
        jarvisPi.listConfigEntries('prompts'),
        jarvisPi.listConfigEntries('extensions'),
      ]);
      setAgentsMd(am);
      setModelsJson(mj);
      setSkillsList(skills.map(s => s.name));
      setPromptsList(prompts.map(p => p.name));
      setExtensionsList(exts.map(e => e.name));
    } catch {
      // ignore
    }
  }, []);

  useEffect(() => {
    if (tab === 'files' && activeProject) {
      loadFiles(activeProject);
    } else if (tab === 'config') {
      loadConfig();
    }
  }, [tab, activeProject, loadFiles, loadConfig]);

  const handleLoadModel = useCallback(async () => {
    const candidate = downloadedModels[0];
    if (!candidate) {
      navigation.navigate(ROUTES.MODELS);
      return;
    }
    setLoadingLocalModel(true);
    try {
      await modelStore.selectModel(candidate);
      appendSystem(`Loaded ${candidate.name} into PocketPal's llama.rn engine.`);
    } catch (e) {
      Alert.alert(
        'Model load failed',
        e instanceof Error ? e.message : String(e),
      );
    } finally {
      setLoadingLocalModel(false);
    }
  }, [appendSystem, downloadedModels, navigation]);

  const ensurePiStarted = useCallback(async (): Promise<boolean> => {
    if (!jarvisPi) {
      Alert.alert('Android only', 'Pi Agent runtime runs natively on Android.');
      return false;
    }
    if (rpcState === 'running') {
      return true;
    }
    if (externalProvider === 'jarvis-local' && !modelLoaded) {
      Alert.alert('No model loaded', DEFAULT_MODEL_FALLBACK_TEXT, [
        {text: 'Models', onPress: () => navigation.navigate(ROUTES.MODELS)},
        ...(downloadedModels.length > 0
          ? [{text: 'Load Model', onPress: () => handleLoadModel()}]
          : []),
        {text: 'Cancel', style: 'cancel'},
      ]);
      return false;
    }
    setRpcState('starting');
    setRpcError(null);
    try {
      let targetUrl = 'http://127.0.0.1:8080/v1';
      let targetKey: string | undefined;
      let targetModel = externalModelId.trim() || 'jarvis-local';

      if (externalProvider === 'jarvis-local') {
        const bridge = await localApiServerStore.ensureRunningForPi();
        targetUrl = bridge.baseUrl;
        targetKey = bridge.apiKey;
        targetModel = bridge.modelId;
        setBridgeUrl(bridge.baseUrl);
      }

      const project =
        activeProject ?? (await jarvisPi.listProjects())[0] ?? null;
      if (!project) {
        throw new Error('Create a workspace project first.');
      }
      setActiveProject(project);

      await jarvisPi.startPiRpc({
        projectDir: project.path,
        bridgeUrl: targetUrl,
        apiKey: targetKey,
        modelId: targetModel,
        provider: externalProvider,
        enableWeb,
        offlineOnly,
      });
      setRpcState('running');
      appendSystem(
        `Official Pi v1.11.0 connected to ${externalProvider === 'jarvis-local' ? targetUrl : externalProvider} (${targetModel})`,
      );
      return true;
    } catch (e) {
      const msg = e instanceof Error ? e.message : String(e);
      setRpcState('error');
      setRpcError(msg);
      appendSystem(`Failed to start Pi: ${msg}`, true);
      return false;
    }
  }, [
    activeProject,
    appendSystem,
    downloadedModels.length,
    enableWeb,
    externalModelId,
    externalProvider,
    handleLoadModel,
    modelLoaded,
    navigation,
    offlineOnly,
    rpcState,
  ]);

  const sendSlashOrPrompt = useCallback(
    async (raw: string, mode: 'prompt' | 'steer' = 'prompt') => {
      const text = raw.trim();
      if (!text || !jarvisPi) {
        return;
      }
      setShowSlashMenu(false);
      setShowFilePicker(false);

      if (text === '/tree') {
        setTab('tree');
        setPromptText('');
        return;
      }
      if (text === '/export') {
        const html = exportSessionToHtml(
          activeProject?.name ?? 'jarvis-session',
          entries.map(e => ({
            role: e.role,
            text: e.tool ? `${e.tool.name}: ${e.tool.output ?? ''}` : e.text,
            thinking: e.thinking,
          })),
        );
        await jarvisPi.exportAndShare(
          `${activeProject?.name ?? 'jarvis'}-session.html`,
          html,
          'text/html',
        );
        setPromptText('');
        return;
      }

      const ready = await ensurePiStarted();
      if (!ready) {
        return;
      }

      setPromptText('');
      if (text === '/compact') {
        await jarvisPi.sendPiRpc(JSON.stringify({type: 'compact'}));
        return;
      }
      if (text === '/new') {
        await jarvisPi.sendPiRpc(JSON.stringify({type: 'new_session'}));
        setEntries([]);
        appendSystem('Started a fresh Pi session.');
        return;
      }
      if (text === '/reload') {
        await jarvisPi.stopPiRpc();
        setRpcState('stopped');
        appendSystem('Reloading Pi extensions & config...');
        setTimeout(() => {
          ensurePiStarted();
        }, 250);
        return;
      }

      setEntries(prev => [
        ...prev,
        {
          id: `usr_${Date.now()}`,
          role: 'user',
          text,
          timestamp: Date.now(),
        },
      ]);
      const payload =
        mode === 'steer'
          ? {type: 'steer', message: text}
          : {type: 'prompt', message: text};
      await jarvisPi.sendPiRpc(JSON.stringify(payload));
      setTimeout(() => chatListRef.current?.scrollToEnd({animated: true}), 50);
    },
    [activeProject?.name, appendSystem, ensurePiStarted, entries],
  );

  const handleAbort = useCallback(async () => {
    if (!jarvisPi) {
      return;
    }
    try {
      await jarvisPi.sendPiRpc(JSON.stringify({type: 'abort'}));
    } catch {
      // ignore
    }
    setIsBusy(false);
    setPendingApproval(null);
  }, []);

  const handlePromptChange = useCallback(
    async (value: string) => {
      setPromptText(value);
      setShowSlashMenu(value.startsWith('/'));
      const atIdx = value.lastIndexOf('@');
      if (atIdx >= 0 && !value.slice(atIdx).includes(' ') && activeProject && jarvisPi) {
        const q = value.slice(atIdx + 1);
        setShowFilePicker(true);
        try {
          const matches = await jarvisPi.searchFiles(activeProject.path, q);
          setFileMatches(matches.slice(0, 12));
        } catch {
          setFileMatches([]);
        }
      } else {
        setShowFilePicker(false);
      }
    },
    [activeProject],
  );

  const handleStartTerminal = useCallback(async () => {
    if (!jarvisPi) {
      return;
    }
    try {
      const res = await jarvisPi.startTerminal(
        activeProject?.path ?? null,
        30,
        80,
      );
      setTermRunning(res.started);
    } catch (e) {
      setTermOutput(
        prev => `${prev}\n[Error: ${e instanceof Error ? e.message : String(e)}]\n`,
      );
    }
  }, [activeProject?.path]);

  const sendTerm = useCallback(async (data: string) => {
    if (!jarvisPi) {
      return;
    }
    await jarvisPi.writeTerminal(data);
  }, []);

  const renderAgentTab = () => (
    <KeyboardAvoidingView
      style={styles.flex}
      behavior={Platform.OS === 'ios' ? 'padding' : undefined}>
      {!modelLoaded && externalProvider === 'jarvis-local' && (
        <Surface
          elevation={1}
          style={[
            styles.banner,
            {backgroundColor: theme.colors.secondaryContainer},
          ]}>
          <View style={styles.flex}>
            <Text
              variant="labelLarge"
              style={{
                color: theme.colors.onSecondaryContainer,
                fontWeight: '700',
              }}>
              No model loaded in Jarvis
            </Text>
            <Text
              variant="bodySmall"
              style={{color: theme.colors.onSecondaryContainer}}>
              {downloadedModels.length > 0
                ? `Tap Load to reuse ${downloadedModels[0].name} inside Pi Agent.`
                : 'Download a GGUF model in Models first.'}
            </Text>
          </View>
          <Button
            mode="contained"
            compact
            loading={loadingLocalModel || modelStore.isContextLoading}
            onPress={handleLoadModel}>
            {downloadedModels.length > 0 ? 'Load Model' : 'Models'}
          </Button>
        </Surface>
      )}

      {rpcError ? (
        <Surface
          elevation={0}
          style={[
            styles.errorBar,
            {backgroundColor: theme.colors.errorContainer},
          ]}>
          <Text
            variant="bodySmall"
            style={{color: theme.colors.onErrorContainer, flex: 1}}
            numberOfLines={3}>
            {rpcError}
          </Text>
          <IconButton
            icon="close"
            size={16}
            onPress={() => setRpcError(null)}
          />
        </Surface>
      ) : null}

      {pendingApproval ? (
        <Surface
          elevation={2}
          style={[
            styles.approvalCard,
            {
              backgroundColor: theme.colors.surfaceVariant,
              borderColor: theme.colors.primary,
            },
          ]}>
          <Text variant="labelLarge" style={{color: theme.colors.onSurface}}>
            Tool running: {pendingApproval.name}
          </Text>
          <Text
            variant="bodySmall"
            numberOfLines={4}
            style={{
              color: theme.colors.onSurfaceVariant,
              fontFamily: Platform.OS === 'android' ? 'monospace' : 'Courier',
              marginVertical: 4,
            }}>
            {pendingApproval.args}
          </Text>
          <View style={styles.rowGap}>
            <Button
              mode="contained"
              compact
              onPress={() => setPendingApproval(null)}>
              Allow
            </Button>
            <Button
              mode="outlined"
              compact
              onPress={() => {
                setAutoApprove(true);
                setPendingApproval(null);
              }}>
              Auto-Approve
            </Button>
            <Button mode="text" compact onPress={handleAbort}>
              Stop
            </Button>
          </View>
        </Surface>
      ) : null}

      <FlatList
        ref={chatListRef}
        data={entries}
        keyExtractor={item => item.id}
        contentContainerStyle={styles.listContent}
        ListEmptyComponent={
          <View style={styles.emptyBox}>
            <Text
              variant="titleMedium"
              style={{color: theme.colors.onSurface, fontWeight: '700'}}>
              Official Pi Coding Agent v1.11.0
            </Text>
            <Text
              variant="bodySmall"
              style={{
                color: theme.colors.onSurfaceVariant,
                textAlign: 'center',
                marginTop: 6,
              }}>
              Powered by PocketPal&apos;s active in-process llama.rn model with
              native OpenAI tool calling. Type / for commands or @ for files.
            </Text>
            <View style={[styles.rowWrap, {marginTop: 12}]}>
              <Chip
                icon="play"
                onPress={ensurePiStarted}
                disabled={rpcState === 'starting'}>
                {rpcState === 'running'
                  ? 'Pi Connected'
                  : rpcState === 'starting'
                    ? 'Starting Pi...'
                    : 'Start Pi RPC'}
              </Chip>
              <Chip
                icon="file-tree"
                onPress={() => setTab('files')}>
                Files
              </Chip>
              <Chip
                icon="console"
                onPress={() => setTab('terminal')}>
                Terminal
              </Chip>
            </View>
          </View>
        }
        renderItem={({item}) => {
          if (item.role === 'tool' && item.tool) {
            return (
              <Surface
                elevation={0}
                style={[
                  styles.toolCard,
                  {
                    backgroundColor: theme.colors.surfaceVariant,
                    borderColor:
                      item.tool.status === 'error'
                        ? theme.colors.error
                        : theme.colors.outlineVariant,
                  },
                ]}>
                <View style={styles.rowBetween}>
                  <Text
                    variant="labelLarge"
                    style={{
                      color: theme.colors.primary,
                      fontWeight: '700',
                    }}>
                    {item.tool.name}
                  </Text>
                  <Text
                    variant="labelSmall"
                    style={{color: theme.colors.onSurfaceVariant}}>
                    {item.tool.status.toUpperCase()}
                  </Text>
                </View>
                {item.tool.diff ? (
                  <ScrollView horizontal style={styles.diffBox}>
                    <Text style={styles.monoSmall}>{item.tool.diff}</Text>
                  </ScrollView>
                ) : null}
                {item.tool.output ? (
                  <Text
                    style={[
                      styles.monoSmall,
                      {color: theme.colors.onSurfaceVariant, marginTop: 4},
                    ]}
                    numberOfLines={12}>
                    {item.tool.output}
                  </Text>
                ) : null}
              </Surface>
            );
          }
          const isUser = item.role === 'user';
          const isSys = item.role === 'system';
          return (
            <View
              style={[
                styles.msgBubble,
                isUser
                  ? {
                      alignSelf: 'flex-end',
                      backgroundColor: theme.colors.primaryContainer,
                    }
                  : isSys
                    ? {
                        alignSelf: 'center',
                        backgroundColor: item.error
                          ? theme.colors.errorContainer
                          : theme.colors.surfaceVariant,
                      }
                    : {
                        alignSelf: 'stretch',
                        backgroundColor: theme.colors.surface,
                        borderWidth: 1,
                        borderColor: theme.colors.outlineVariant,
                      },
              ]}>
              {item.thinking ? (
                <Text
                  variant="bodySmall"
                  style={{
                    color: theme.colors.onSurfaceVariant,
                    fontStyle: 'italic',
                    marginBottom: 4,
                  }}>
                  {item.thinking}
                </Text>
              ) : null}
              <Text
                selectable
                variant="bodyMedium"
                style={{
                  color: isUser
                    ? theme.colors.onPrimaryContainer
                    : item.error
                      ? theme.colors.onErrorContainer
                      : theme.colors.onSurface,
                }}>
                {item.text || (item.streaming ? '...' : '')}
              </Text>
            </View>
          );
        }}
      />

      {showSlashMenu ? (
        <Surface
          elevation={2}
          style={[
            styles.popupMenu,
            {backgroundColor: theme.colors.surfaceVariant},
          ]}>
          <ScrollView style={{maxHeight: 170}}>
            {PI_SLASH_COMMANDS.filter(c =>
              c.command.startsWith(promptText.trim().split(' ')[0]),
            ).map(cmd => (
              <Pressable
                key={cmd.command}
                style={styles.popupRow}
                onPress={() => {
                  if (cmd.localAction) {
                    sendSlashOrPrompt(cmd.command);
                  } else {
                    setPromptText(`${cmd.command} `);
                    setShowSlashMenu(false);
                  }
                }}>
                <Text
                  variant="labelLarge"
                  style={{color: theme.colors.primary, width: 92}}>
                  {cmd.command}
                </Text>
                <Text
                  variant="bodySmall"
                  style={{color: theme.colors.onSurfaceVariant, flex: 1}}>
                  {cmd.description}
                </Text>
              </Pressable>
            ))}
          </ScrollView>
        </Surface>
      ) : null}

      {showFilePicker && fileMatches.length > 0 ? (
        <Surface
          elevation={2}
          style={[
            styles.popupMenu,
            {backgroundColor: theme.colors.surfaceVariant},
          ]}>
          <ScrollView style={{maxHeight: 150}}>
            {fileMatches.map(f => (
              <Pressable
                key={f}
                style={styles.popupRow}
                onPress={() => {
                  const idx = promptText.lastIndexOf('@');
                  setPromptText(`${promptText.slice(0, idx)}@${f} `);
                  setShowFilePicker(false);
                }}>
                <Text
                  variant="bodySmall"
                  style={{color: theme.colors.onSurface}}>
                  @{f}
                </Text>
              </Pressable>
            ))}
          </ScrollView>
        </Surface>
      ) : null}

      <View
        style={[
          styles.composer,
          {
            backgroundColor: theme.colors.surface,
            borderTopColor: theme.colors.outlineVariant,
            paddingBottom: Math.max(insets.bottom, 8),
          },
        ]}>
        <View style={styles.rowBetween}>
          <View style={styles.rowGap}>
            <Chip
              compact
              selected={autoApprove}
              onPress={() => setAutoApprove(v => !v)}>
              {autoApprove ? 'Auto-approve' : 'Ask tools'}
            </Chip>
            {compacting ? (
              <ActivityIndicator size="small" />
            ) : null}
          </View>
          <View style={styles.rowGap}>
            {isBusy ? (
              <Button mode="text" compact onPress={handleAbort}>
                Stop (Esc)
              </Button>
            ) : null}
          </View>
        </View>
        <View style={styles.inputRow}>
          <TextInput
            value={promptText}
            onChangeText={handlePromptChange}
            placeholder="Ask Pi to edit files, run tests, /compact, @file..."
            placeholderTextColor={theme.colors.onSurfaceVariant}
            multiline
            style={[
              styles.promptInput,
              {
                color: theme.colors.onSurface,
                backgroundColor: theme.colors.surfaceVariant,
              },
            ]}
          />
          {isBusy ? (
            <Button
              mode="contained-tonal"
              compact
              onPress={() => sendSlashOrPrompt(promptText, 'steer')}>
              Steer
            </Button>
          ) : (
            <Button
              mode="contained"
              compact
              disabled={!promptText.trim()}
              onPress={() => sendSlashOrPrompt(promptText, 'prompt')}>
              Send
            </Button>
          )}
        </View>
      </View>
    </KeyboardAvoidingView>
  );

  const renderFilesTab = () => (
    <View style={[styles.flex, {padding: 12}]}>
      <ScrollView horizontal showsHorizontalScrollIndicator={false} style={{maxHeight: 40}}>
        <View style={styles.rowGap}>
          {projects.map(p => (
            <Chip
              key={p.path}
              selected={activeProject?.path === p.path}
              onPress={() => {
                setActiveProject(p);
                setSelectedFilePath(null);
              }}>
              {p.name}
            </Chip>
          ))}
        </View>
      </ScrollView>
      <View style={[styles.inputRow, {marginVertical: 8}]}>
        <TextInput
          value={newProjectName}
          onChangeText={setNewProjectName}
          placeholder="New project name"
          placeholderTextColor={theme.colors.onSurfaceVariant}
          style={[
            styles.promptInput,
            {
              color: theme.colors.onSurface,
              backgroundColor: theme.colors.surfaceVariant,
            },
          ]}
        />
        <Button
          mode="contained"
          compact
          onPress={async () => {
            if (!jarvisPi || !newProjectName.trim()) {
              return;
            }
            const created = await jarvisPi.createProject(newProjectName.trim());
            setNewProjectName('');
            const projs = await jarvisPi.listProjects();
            setProjects(projs);
            setActiveProject(created);
            loadFiles(created);
          }}>
          Create
        </Button>
      </View>
      {selectedFilePath ? (
        <View style={styles.flex}>
          <View style={styles.rowBetween}>
            <Text
              variant="labelLarge"
              numberOfLines={1}
              style={{color: theme.colors.primary, flex: 1}}>
              {selectedFilePath.split('/').pop()}
            </Text>
            <Button
              mode="text"
              compact
              onPress={() => setSelectedFilePath(null)}>
              Back
            </Button>
            <Button
              mode="contained"
              compact
              disabled={!fileDirty}
              onPress={async () => {
                if (!jarvisPi) {
                  return;
                }
                await jarvisPi.writeFile(selectedFilePath, selectedFileContent);
                setFileDirty(false);
                Alert.alert('Saved', 'File written to workspace.');
              }}>
              Save
            </Button>
          </View>
          <TextInput
            value={selectedFileContent}
            onChangeText={v => {
              setSelectedFileContent(v);
              setFileDirty(true);
            }}
            multiline
            textAlignVertical="top"
            style={[
              styles.codeEditor,
              {
                color: theme.colors.onSurface,
                backgroundColor: theme.colors.surfaceVariant,
              },
            ]}
          />
        </View>
      ) : (
        <ScrollView style={styles.flex}>
          {files.map(entry => (
            <Pressable
              key={entry.path}
              style={[
                styles.fileRow,
                {paddingLeft: 8 + entry.depth * 14},
              ]}
              onPress={async () => {
                if (!entry.isDirectory && jarvisPi) {
                  const content = await jarvisPi.readFile(entry.path);
                  setSelectedFilePath(entry.path);
                  setSelectedFileContent(content);
                  setFileDirty(false);
                }
              }}>
              <Text
                variant="bodyMedium"
                style={{
                  color: entry.isDirectory
                    ? theme.colors.primary
                    : theme.colors.onSurface,
                  flex: 1,
                }}>
                {entry.isDirectory ? `▸ ${entry.name}/` : `• ${entry.name}`}
              </Text>
              {!entry.isDirectory ? (
                <Text
                  variant="labelSmall"
                  style={{color: theme.colors.onSurfaceVariant}}>
                  {entry.size} B
                </Text>
              ) : null}
            </Pressable>
          ))}
        </ScrollView>
      )}
    </View>
  );

  const renderTreeTab = () => (
    <ScrollView contentContainerStyle={{padding: 12}}>
      <View style={styles.rowWrap}>
        <Button
          mode="outlined"
          compact
          onPress={() => sendSlashOrPrompt('/compact')}>
          /compact
        </Button>
        <Button
          mode="outlined"
          compact
          onPress={() => sendSlashOrPrompt('/fork')}>
          /fork
        </Button>
        <Button
          mode="outlined"
          compact
          onPress={() => sendSlashOrPrompt('/new')}>
          /new
        </Button>
        <Button
          mode="contained-tonal"
          compact
          onPress={() => sendSlashOrPrompt('/export')}>
          /export HTML
        </Button>
      </View>
      <Divider style={{marginVertical: 12}} />
      <Text variant="titleSmall" style={{color: theme.colors.onSurface}}>
        Session Timeline ({entries.length} nodes)
      </Text>
      {entries.map((e, i) => (
        <View
          key={e.id}
          style={[
            styles.treeNode,
            {borderLeftColor: theme.colors.primary},
          ]}>
          <Text
            variant="labelSmall"
            style={{color: theme.colors.primary, fontWeight: '700'}}>
            #{i + 1} · {e.role.toUpperCase()}
            {e.tool ? ` · ${e.tool.name}` : ''}
          </Text>
          <Text
            variant="bodySmall"
            numberOfLines={2}
            style={{color: theme.colors.onSurfaceVariant}}>
            {e.tool ? e.tool.output ?? JSON.stringify(e.tool.args) : e.text}
          </Text>
        </View>
      ))}
    </ScrollView>
  );

  const renderTerminalTab = () => (
    <View style={styles.flex}>
      <View style={[styles.rowBetween, {paddingHorizontal: 12, paddingTop: 8}]}>
        <Text variant="labelLarge" style={{color: theme.colors.onSurface}}>
          BusyBox ash PTY (W^X safe)
        </Text>
        <Button
          mode={termRunning ? 'outlined' : 'contained'}
          compact
          onPress={() =>
            termRunning ? jarvisPi?.stopTerminal() : handleStartTerminal()
          }>
          {termRunning ? 'Stop' : 'Start Shell'}
        </Button>
      </View>
      <ScrollView
        ref={termScrollRef}
        style={[styles.termScreen, {backgroundColor: '#070B14'}]}
        contentContainerStyle={{padding: 10}}>
        <Text selectable style={styles.termText}>
          {termOutput}
        </Text>
      </ScrollView>
      <ScrollView
        horizontal
        showsHorizontalScrollIndicator={false}
        style={[styles.keyBar, {backgroundColor: theme.colors.surfaceVariant}]}>
        {[
          {label: 'Tab', data: '\t'},
          {label: 'Esc', data: '\x1b'},
          {label: 'Ctrl+C', data: '\x03'},
          {label: '/', data: '/'},
          {label: '@', data: '@'},
          {label: '↑', data: '\x1b[A'},
          {label: '↓', data: '\x1b[B'},
          {label: 'node -v', data: 'node -v\n'},
          {label: 'pi -v', data: 'pi --version\n'},
          {label: 'Clear', data: 'clear\n'},
        ].map(k => (
          <Chip
            key={k.label}
            compact
            style={{marginRight: 6}}
            onPress={() => sendTerm(k.data)}>
            {k.label}
          </Chip>
        ))}
      </ScrollView>
      <View
        style={[
          styles.inputRow,
          {
            padding: 8,
            paddingBottom: Math.max(insets.bottom, 8),
            backgroundColor: theme.colors.surface,
          },
        ]}>
        <TextInput
          value={termInput}
          onChangeText={setTermInput}
          placeholder="Type shell command (e.g. ls, git status, pi)..."
          placeholderTextColor={theme.colors.onSurfaceVariant}
          autoCapitalize="none"
          autoCorrect={false}
          onSubmitEditing={() => {
            sendTerm(`${termInput}\n`);
            setTermInput('');
          }}
          style={[
            styles.promptInput,
            {
              color: theme.colors.onSurface,
              backgroundColor: theme.colors.surfaceVariant,
              fontFamily: Platform.OS === 'android' ? 'monospace' : 'Courier',
            },
          ]}
        />
        <Button
          mode="contained"
          compact
          onPress={() => {
            sendTerm(`${termInput}\n`);
            setTermInput('');
          }}>
          Run
        </Button>
      </View>
    </View>
  );

  const renderConfigTab = () => (
    <ScrollView contentContainerStyle={{padding: 12, paddingBottom: 32}}>
      <Surface
        elevation={1}
        style={[
          styles.configCard,
          {backgroundColor: theme.colors.surface},
        ]}>
        <Text variant="titleSmall" style={{color: theme.colors.onSurface}}>
          Default Digital Assistant
        </Text>
        <Text variant="bodySmall" style={{color: theme.colors.onSurfaceVariant, marginVertical: 4}}>
          Status: {isDefaultAssistant ? 'Jarvis is Default Assistant' : 'Not set'}
        </Text>
        <Button
          mode="outlined"
          compact
          onPress={async () => {
            if (jarvisAssistant) {
              const ok = await jarvisAssistant.requestDefaultAssistant();
              setIsDefaultAssistant(ok);
            }
          }}>
          Set Jarvis as Default Assistant
        </Button>
      </Surface>

      <Surface
        elevation={1}
        style={[styles.configCard, {backgroundColor: theme.colors.surface}]}>
        <Text variant="titleSmall" style={{color: theme.colors.onSurface}}>
          Provider & Web Extension
        </Text>
        <View style={[styles.rowWrap, {marginVertical: 8}]}>
          {['jarvis-local', 'openai', 'anthropic', 'google', 'openrouter'].map(
            p => (
              <Chip
                key={p}
                selected={externalProvider === p}
                onPress={() => setExternalProvider(p)}>
                {p}
              </Chip>
            ),
          )}
        </View>
        {externalProvider !== 'jarvis-local' ? (
          <TextInput
            value={externalModelId}
            onChangeText={setExternalModelId}
            placeholder="Remote model ID (e.g. gpt-4o-mini, claude-3-7-sonnet)"
            placeholderTextColor={theme.colors.onSurfaceVariant}
            style={[
              styles.promptInput,
              {
                color: theme.colors.onSurface,
                backgroundColor: theme.colors.surfaceVariant,
                marginBottom: 8,
              },
            ]}
          />
        ) : null}
        <View style={styles.rowBetween}>
          <Text variant="bodyMedium" style={{color: theme.colors.onSurface}}>
            Free Web Search Extension (`jarvis-web`)
          </Text>
          <Switch value={enableWeb} onValueChange={setEnableWeb} />
        </View>
        <View style={[styles.rowBetween, {marginTop: 6}]}>
          <Text variant="bodyMedium" style={{color: theme.colors.onSurface}}>
            Strict Offline-Only Mode
          </Text>
          <Switch value={offlineOnly} onValueChange={setOfflineOnly} />
        </View>
      </Surface>

      <Surface
        elevation={1}
        style={[styles.configCard, {backgroundColor: theme.colors.surface}]}>
        <Text variant="titleSmall" style={{color: theme.colors.onSurface}}>
          W^X & Bundled Runtime Self-Test
        </Text>
        <Text variant="bodySmall" style={{color: theme.colors.onSurfaceVariant}}>
          Node: {runtime?.hasNode ? 'OK' : 'Missing'} · BusyBox:{' '}
          {runtime?.hasBusybox ? 'OK' : 'Missing'} · Git:{' '}
          {runtime?.hasGit ? 'OK' : 'Missing'} · rg:{' '}
          {runtime?.hasRg ? 'OK' : 'Missing'} · Pi:{' '}
          {runtime?.piExtracted ? runtime.piVersion : 'Pending extraction'}
        </Text>
        <Button
          mode="contained-tonal"
          compact
          style={{marginTop: 8, alignSelf: 'flex-start'}}
          onPress={async () => {
            if (!jarvisPi) {
              return;
            }
            const res = await jarvisPi.runWxSelfTest();
            setWxTestOutput(`exit=${res.exitCode}\n${res.output}`);
            refreshStatusAndProjects();
          }}>
          Run W^X Self-Test
        </Button>
        {wxTestOutput ? (
          <Text
            selectable
            style={[
              styles.monoSmall,
              {color: theme.colors.onSurfaceVariant, marginTop: 8},
            ]}>
            {wxTestOutput}
          </Text>
        ) : null}
      </Surface>

      <Surface
        elevation={1}
        style={[styles.configCard, {backgroundColor: theme.colors.surface}]}>
        <Text variant="titleSmall" style={{color: theme.colors.onSurface}}>
          AGENTS.md
        </Text>
        <TextInput
          value={agentsMd}
          onChangeText={setAgentsMd}
          multiline
          style={[
            styles.configEditor,
            {
              color: theme.colors.onSurface,
              backgroundColor: theme.colors.surfaceVariant,
            },
          ]}
        />
        <Button
          mode="contained"
          compact
          style={{alignSelf: 'flex-end', marginTop: 6}}
          onPress={async () => {
            await jarvisPi?.writeConfigText('AGENTS.md', agentsMd);
            Alert.alert('Saved', 'AGENTS.md updated.');
          }}>
          Save AGENTS.md
        </Button>
      </Surface>

      <Surface
        elevation={1}
        style={[styles.configCard, {backgroundColor: theme.colors.surface}]}>
        <Text variant="titleSmall" style={{color: theme.colors.onSurface}}>
          models.json (Local + External Providers)
        </Text>
        <TextInput
          value={modelsJson}
          onChangeText={setModelsJson}
          multiline
          style={[
            styles.configEditor,
            {
              color: theme.colors.onSurface,
              backgroundColor: theme.colors.surfaceVariant,
              fontFamily: Platform.OS === 'android' ? 'monospace' : 'Courier',
            },
          ]}
        />
        <Button
          mode="contained"
          compact
          style={{alignSelf: 'flex-end', marginTop: 6}}
          onPress={async () => {
            await jarvisPi?.writeConfigText('models.json', modelsJson);
            Alert.alert('Saved', 'models.json updated.');
          }}>
          Save models.json
        </Button>
      </Surface>

      <Surface
        elevation={1}
        style={[styles.configCard, {backgroundColor: theme.colors.surface}]}>
        <Text variant="titleSmall" style={{color: theme.colors.onSurface}}>
          Installed Ecosystem
        </Text>
        <Text variant="bodySmall" style={{color: theme.colors.onSurfaceVariant}}>
          Skills: {skillsList.length ? skillsList.join(', ') : 'None yet (~/.pi/agent/skills)'}
        </Text>
        <Text variant="bodySmall" style={{color: theme.colors.onSurfaceVariant}}>
          Prompts: {promptsList.length ? promptsList.join(', ') : 'None yet (~/.pi/agent/prompts)'}
        </Text>
        <Text variant="bodySmall" style={{color: theme.colors.onSurfaceVariant}}>
          Extensions: jarvis-web{extensionsList.length ? `, ${extensionsList.join(', ')}` : ''}
        </Text>
      </Surface>
    </ScrollView>
  );

  return (
    <View
      style={[
        styles.flex,
        {backgroundColor: theme.colors.background},
      ]}>
      {/* Status strip */}
      <View
        style={[
          styles.statusStrip,
          {
            backgroundColor: theme.colors.surface,
            borderBottomColor: theme.colors.outlineVariant,
          },
        ]}>
        <View style={styles.flex}>
          <Text
            variant="labelLarge"
            numberOfLines={1}
            style={{color: theme.colors.onSurface, fontWeight: '700'}}>
            {activeLocalModel ? activeLocalModel.name : 'No active model'} ·{' '}
            {modelLoaded ? 'Loaded' : 'Unloaded'}
          </Text>
          <Text
            variant="labelSmall"
            numberOfLines={1}
            style={{color: theme.colors.onSurfaceVariant}}>
            {bridgeUrl
              ? `${bridgeUrl} · OpenAI tools ON`
              : 'In-process llama.rn bridge ready'}
          </Text>
        </View>
        <Chip
          compact
          style={{
            backgroundColor:
              rpcState === 'running'
                ? theme.colors.primaryContainer
                : theme.colors.surfaceVariant,
          }}>
          {rpcState === 'running' ? 'Pi LIVE' : rpcState.toUpperCase()}
        </Chip>
      </View>

      {/* Tabs */}
      <ScrollView
        horizontal
        showsHorizontalScrollIndicator={false}
        style={[
          styles.tabBar,
          {
            backgroundColor: theme.colors.surface,
            borderBottomColor: theme.colors.outlineVariant,
          },
        ]}>
        {(
          [
            {id: 'agent', label: 'Agent'},
            {id: 'files', label: 'Files'},
            {id: 'tree', label: 'Tree'},
            {id: 'terminal', label: 'Terminal'},
            {id: 'config', label: 'Config'},
          ] as Array<{id: PiTab; label: string}>
        ).map(t => (
          <Chip
            key={t.id}
            compact
            selected={tab === t.id}
            style={{marginRight: 6}}
            onPress={() => setTab(t.id)}>
            {t.label}
          </Chip>
        ))}
      </ScrollView>

      {tab === 'agent' && renderAgentTab()}
      {tab === 'files' && renderFilesTab()}
      {tab === 'tree' && renderTreeTab()}
      {tab === 'terminal' && renderTerminalTab()}
      {tab === 'config' && renderConfigTab()}
    </View>
  );
});

const styles = StyleSheet.create({
  flex: {flex: 1},
  statusStrip: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 12,
    paddingVertical: 8,
    borderBottomWidth: StyleSheet.hairlineWidth,
    gap: 8,
  },
  tabBar: {
    maxHeight: 46,
    paddingHorizontal: 10,
    paddingVertical: 6,
    borderBottomWidth: StyleSheet.hairlineWidth,
  },
  banner: {
    flexDirection: 'row',
    alignItems: 'center',
    margin: 10,
    padding: 12,
    borderRadius: 14,
    gap: 10,
  },
  errorBar: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 12,
    paddingVertical: 6,
  },
  approvalCard: {
    margin: 10,
    padding: 12,
    borderRadius: 14,
    borderWidth: 1,
  },
  listContent: {
    padding: 12,
    gap: 8,
    flexGrow: 1,
  },
  emptyBox: {
    flex: 1,
    justifyContent: 'center',
    alignItems: 'center',
    paddingHorizontal: 24,
    paddingVertical: 48,
  },
  msgBubble: {
    borderRadius: 14,
    padding: 10,
    maxWidth: '94%',
  },
  toolCard: {
    borderRadius: 12,
    borderWidth: 1,
    padding: 10,
  },
  diffBox: {
    marginTop: 6,
    padding: 6,
    backgroundColor: '#0b1220',
    borderRadius: 6,
  },
  monoSmall: {
    fontFamily: Platform.OS === 'android' ? 'monospace' : 'Courier',
    fontSize: 11,
    color: '#cbd5e1',
  },
  popupMenu: {
    marginHorizontal: 10,
    borderRadius: 12,
    paddingVertical: 4,
  },
  popupRow: {
    flexDirection: 'row',
    paddingHorizontal: 12,
    paddingVertical: 8,
    alignItems: 'center',
  },
  composer: {
    borderTopWidth: StyleSheet.hairlineWidth,
    paddingHorizontal: 10,
    paddingTop: 6,
    gap: 6,
  },
  inputRow: {
    flexDirection: 'row',
    alignItems: 'flex-end',
    gap: 8,
  },
  promptInput: {
    flex: 1,
    borderRadius: 12,
    paddingHorizontal: 12,
    paddingVertical: 8,
    maxHeight: 110,
    fontSize: 14,
  },
  codeEditor: {
    flex: 1,
    borderRadius: 10,
    padding: 10,
    marginTop: 6,
    fontFamily: Platform.OS === 'android' ? 'monospace' : 'Courier',
    fontSize: 12,
  },
  fileRow: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingVertical: 9,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: 'rgba(148,163,184,0.2)',
  },
  treeNode: {
    borderLeftWidth: 2,
    paddingLeft: 10,
    paddingVertical: 6,
    marginTop: 8,
  },
  termScreen: {
    flex: 1,
    margin: 8,
    borderRadius: 10,
  },
  termText: {
    fontFamily: Platform.OS === 'android' ? 'monospace' : 'Courier',
    fontSize: 12,
    color: '#a5f3fc',
  },
  keyBar: {
    maxHeight: 42,
    paddingHorizontal: 8,
    paddingVertical: 4,
  },
  configCard: {
    borderRadius: 14,
    padding: 12,
    marginBottom: 10,
  },
  configEditor: {
    borderRadius: 8,
    padding: 8,
    marginTop: 6,
    minHeight: 90,
    textAlignVertical: 'top',
    fontSize: 12,
  },
  rowBetween: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
  },
  rowGap: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
  },
  rowWrap: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: 8,
    justifyContent: 'center',
  },
});
