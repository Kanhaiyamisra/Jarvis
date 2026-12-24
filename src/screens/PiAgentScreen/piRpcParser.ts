/**
 * Pure parser for `@earendil-works/pi-coding-agent` v1.11.0 `--mode rpc` JSONL output.
 */

export type ParsedPiEvent =
  | {kind: 'text_delta'; delta: string}
  | {kind: 'thinking_delta'; delta: string}
  | {kind: 'message_start'; role: string}
  | {kind: 'message_end'; role: string; text?: string; errorMessage?: string}
  | {
      kind: 'tool_start';
      toolCallId: string;
      toolName: string;
      args: Record<string, unknown>;
    }
  | {
      kind: 'tool_update';
      toolCallId: string;
      toolName: string;
      output: string;
    }
  | {
      kind: 'tool_end';
      toolCallId: string;
      toolName: string;
      output: string;
      isError: boolean;
      diff?: string;
    }
  | {kind: 'agent_start'}
  | {kind: 'agent_end'}
  | {kind: 'compaction_start'}
  | {kind: 'compaction_end'; summary?: string}
  | {
      kind: 'response';
      command?: string;
      success: boolean;
      data?: Record<string, unknown>;
      error?: string;
    }
  | {kind: 'raw'; event: Record<string, unknown>};

function extractToolText(result: unknown): string {
  if (typeof result === 'string') {
    return result;
  }
  if (!result || typeof result !== 'object') {
    return '';
  }
  const obj = result as Record<string, unknown>;
  if (Array.isArray(obj.content)) {
    const parts: string[] = [];
    for (const item of obj.content) {
      if (item && typeof item === 'object') {
        const rec = item as Record<string, unknown>;
        if (typeof rec.text === 'string') {
          parts.push(rec.text);
        }
      }
    }
    if (parts.length > 0) {
      return parts.join('\n');
    }
  }
  if (typeof obj.text === 'string') {
    return obj.text;
  }
  try {
    return JSON.stringify(result, null, 2);
  } catch {
    return String(result);
  }
}

function extractDiff(result: unknown): string | undefined {
  if (!result || typeof result !== 'object') {
    return undefined;
  }
  const obj = result as Record<string, unknown>;
  const details = obj.details as Record<string, unknown> | undefined;
  if (details && typeof details.diff === 'string') {
    return details.diff;
  }
  if (typeof obj.diff === 'string') {
    return obj.diff;
  }
  return undefined;
}

export function parsePiRpcLine(line: string): ParsedPiEvent | null {
  const trimmed = line.trim();
  if (!trimmed || !trimmed.startsWith('{')) {
    return null;
  }
  let event: Record<string, unknown>;
  try {
    event = JSON.parse(trimmed);
  } catch {
    return null;
  }

  const type = typeof event.type === 'string' ? event.type : '';
  switch (type) {
    case 'response':
      return {
        kind: 'response',
        command: typeof event.command === 'string' ? event.command : undefined,
        success: event.success === true,
        data:
          event.data && typeof event.data === 'object'
            ? (event.data as Record<string, unknown>)
            : undefined,
        error: typeof event.error === 'string' ? event.error : undefined,
      };
    case 'agent_start':
      return {kind: 'agent_start'};
    case 'agent_end':
      return {kind: 'agent_end'};
    case 'auto_compaction_start':
    case 'compaction_start':
      return {kind: 'compaction_start'};
    case 'auto_compaction_end':
    case 'compaction_end':
      return {
        kind: 'compaction_end',
        summary:
          typeof event.summary === 'string'
            ? event.summary
            : typeof (event.result as Record<string, unknown> | undefined)?.summary === 'string'
              ? ((event.result as Record<string, unknown>).summary as string)
              : undefined,
      };
    case 'message_start': {
      const msg = (event.message ?? {}) as Record<string, unknown>;
      return {
        kind: 'message_start',
        role: typeof msg.role === 'string' ? msg.role : 'assistant',
      };
    }
    case 'message_update': {
      const ae = (event.assistantMessageEvent ?? {}) as Record<string, unknown>;
      if (ae.type === 'text_delta' && typeof ae.delta === 'string') {
        return {kind: 'text_delta', delta: ae.delta};
      }
      if (ae.type === 'thinking_delta' && typeof ae.delta === 'string') {
        return {kind: 'thinking_delta', delta: ae.delta};
      }
      return null;
    }
    case 'message_end': {
      const msg = (event.message ?? {}) as Record<string, unknown>;
      const role = typeof msg.role === 'string' ? msg.role : 'assistant';
      const errorMessage =
        typeof msg.errorMessage === 'string' ? msg.errorMessage : undefined;
      let text: string | undefined;
      if (Array.isArray(msg.content)) {
        text = msg.content
          .map(part =>
            part && typeof part === 'object' && typeof (part as Record<string, unknown>).text === 'string'
              ? ((part as Record<string, unknown>).text as string)
              : '',
          )
          .join('');
      } else if (typeof msg.content === 'string') {
        text = msg.content;
      }
      return {kind: 'message_end', role, text, errorMessage};
    }
    case 'tool_execution_start':
      return {
        kind: 'tool_start',
        toolCallId:
          typeof event.toolCallId === 'string'
            ? event.toolCallId
            : `tool_${Date.now()}`,
        toolName:
          typeof event.toolName === 'string' ? event.toolName : 'tool',
        args:
          event.args && typeof event.args === 'object'
            ? (event.args as Record<string, unknown>)
            : {},
      };
    case 'tool_execution_update':
      return {
        kind: 'tool_update',
        toolCallId:
          typeof event.toolCallId === 'string' ? event.toolCallId : '',
        toolName:
          typeof event.toolName === 'string' ? event.toolName : 'tool',
        output: extractToolText(event.partialResult ?? event.result),
      };
    case 'tool_execution_end':
      return {
        kind: 'tool_end',
        toolCallId:
          typeof event.toolCallId === 'string' ? event.toolCallId : '',
        toolName:
          typeof event.toolName === 'string' ? event.toolName : 'tool',
        output: extractToolText(event.result),
        isError: event.isError === true,
        diff: extractDiff(event.result),
      };
    default:
      return {kind: 'raw', event};
  }
}

/**
 * Strips terminal ANSI CSI/OSC escape sequences for clean mobile monospace display.
 */
export function stripAnsi(text: string): string {
  return text
    .replace(/\x1b\][^\x07]*(?:\x07|\x1b\\)/g, '')
    .replace(/\x1b\[[0-9;?]*[ -/]*[@-~]/g, '')
    .replace(/\r\n/g, '\n')
    .replace(/\r/g, '');
}

/**
 * Builds a clean standalone HTML export of a Pi Agent session.
 */
export function exportSessionToHtml(
  title: string,
  entries: Array<{role: string; text: string; thinking?: string}>,
): string {
  const esc = (s: string) =>
    s
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;');
  const body = entries
    .map(
      e => `<section class="msg ${esc(e.role)}">
  <div class="role">${esc(e.role.toUpperCase())}</div>
  ${e.thinking ? `<details><summary>Thinking</summary><pre>${esc(e.thinking)}</pre></details>` : ''}
  <pre>${esc(e.text)}</pre>
</section>`,
    )
    .join('\n');
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>${esc(title)} — Jarvis Pi Session</title>
<style>
body{font-family:system-ui,sans-serif;background:#0b1220;color:#e2e8f0;padding:16px;max-width:860px;margin:0 auto}
.msg{border:1px solid #1e293b;border-radius:12px;padding:12px;margin:10px 0;background:#111827}
.msg.user{border-color:#22d3ee}
.role{font-size:11px;font-weight:700;letter-spacing:.08em;color:#22d3ee;margin-bottom:6px}
pre{white-space:pre-wrap;word-break:break-word;margin:0;font-family:ui-monospace,monospace;font-size:13px}
footer{margin-top:24px;font-size:12px;color:#94a3b8;text-align:center}
</style>
</head>
<body>
<h1>${esc(title)}</h1>
${body}
<footer>Exported from Jarvis · Created by Kanhaiya Mishra · Powered by Official Pi Coding Agent</footer>
</body>
</html>`;
}
