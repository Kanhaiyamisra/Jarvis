import type {RNLlamaOAICompatibleMessage} from 'llama.rn';

import {
  ApiCompletionParams,
  CompletionParams,
  CompletionResult,
  toApiCompletionParams,
  ToolCall,
} from '../../utils/completionTypes';

export const DEFAULT_MAX_TOKENS = 1024;
export const MAX_TOKENS_LIMIT = 16384;

export interface WireError {
  status: number;
  message: string;
  type: string;
  code: string;
}

export interface OpenAIToolCall {
  id: string;
  type: 'function';
  function: {
    name: string;
    arguments: string;
  };
}

export interface OpenAIToolCallDelta {
  index: number;
  id?: string;
  type?: 'function';
  function: {
    name?: string;
    arguments?: string;
  };
}

export interface ValidatedChat {
  messages: RNLlamaOAICompatibleMessage[];
  nPredict: number;
  stop: string[] | undefined;
  sampling: Partial<CompletionParams>;
  responseFormat: CompletionParams['response_format'] | undefined;
  enableThinking: boolean | undefined;
  tools: unknown[] | undefined;
  toolChoice: unknown | undefined;
  parallelToolCalls: boolean | undefined;
  stream: boolean;
  includeUsage: boolean;
}

export type ValidatedChatRequest =
  | {ok: true; request: ValidatedChat}
  | {ok: false; error: WireError};

type Json = Record<string, unknown>;

const ROLES = new Set(['system', 'user', 'assistant', 'tool']);

const SAMPLING_FIELDS: [string, keyof CompletionParams][] = [
  ['temperature', 'temperature'],
  ['top_p', 'top_p'],
  ['top_k', 'top_k'],
  ['min_p', 'min_p'],
  ['seed', 'seed'],
  ['frequency_penalty', 'penalty_freq'],
  ['presence_penalty', 'penalty_present'],
  ['repeat_penalty', 'penalty_repeat'],
];

class RequestError extends Error {
  constructor(
    message: string,
    readonly code: 'invalid_request' | 'unsupported_parameter',
  ) {
    super(message);
  }
}

const isObject = (value: unknown): value is Json =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

const isPresent = (value: unknown) => value !== undefined && value !== null;

function unsupported(name: string): never {
  throw new RequestError(`${name} is not supported`, 'unsupported_parameter');
}

function invalid(message: string): never {
  throw new RequestError(message, 'invalid_request');
}

function rejectUnsupported(body: Json) {
  if (isPresent(body.n) && body.n !== 1) {
    unsupported('n');
  }
  if (body.logprobs === true) {
    unsupported('logprobs');
  }
}

function validateTools(tools: unknown): unknown[] | undefined {
  if (!isPresent(tools)) {
    return undefined;
  }
  if (!Array.isArray(tools)) {
    invalid('tools must be an array');
  }
  if (tools.length === 0) {
    return undefined;
  }
  for (const tool of tools) {
    if (!isObject(tool) || tool.type !== 'function' || !isObject(tool.function)) {
      invalid('each tool must be a function tool object');
    }
    if (typeof tool.function.name !== 'string' || tool.function.name.length === 0) {
      invalid('each tool function must have a non-empty name');
    }
  }
  return tools;
}

function validateToolChoice(toolChoice: unknown): unknown | undefined {
  if (!isPresent(toolChoice)) {
    return undefined;
  }
  if (
    typeof toolChoice === 'string' &&
    ['none', 'auto', 'required'].includes(toolChoice)
  ) {
    return toolChoice;
  }
  if (
    isObject(toolChoice) &&
    toolChoice.type === 'function' &&
    isObject(toolChoice.function) &&
    typeof toolChoice.function.name === 'string'
  ) {
    return toolChoice;
  }
  invalid('tool_choice must be none, auto, required, or a function selector');
}

function normalizeIncomingToolCalls(raw: unknown): OpenAIToolCall[] {
  if (!Array.isArray(raw)) {
    invalid('tool_calls must be an array');
  }
  return raw.map((tc, index) => {
    if (!isObject(tc) || !isObject(tc.function)) {
      invalid('each tool_call must be a function call object');
    }
    const name = tc.function.name;
    if (typeof name !== 'string' || name.length === 0) {
      invalid('each tool_call function must have a name');
    }
    const rawArgs = tc.function.arguments;
    const args =
      typeof rawArgs === 'string' ? rawArgs : JSON.stringify(rawArgs ?? {});
    return {
      id: typeof tc.id === 'string' && tc.id.length > 0 ? tc.id : `call_${index}`,
      type: 'function',
      function: {name, arguments: args},
    };
  });
}

function messageContent(
  content: unknown,
  allowNull: boolean,
): string | Array<Record<string, unknown>> {
  if (content === null || content === undefined) {
    if (allowNull) {
      return '';
    }
    invalid('message content must be a string or an array of parts');
  }
  if (typeof content === 'string') {
    return content;
  }
  if (!Array.isArray(content)) {
    invalid('message content must be a string or an array of parts');
  }
  let hasImage = false;
  const parts: Array<Record<string, unknown>> = [];
  for (const part of content) {
    if (!isObject(part)) {
      invalid('content parts must be objects');
    }
    if (part.type === 'text') {
      if (typeof part.text !== 'string') {
        invalid('text parts need a string text');
      }
      parts.push({type: 'text', text: part.text});
    } else if (
      part.type === 'image_url' &&
      isObject(part.image_url) &&
      typeof part.image_url.url === 'string'
    ) {
      hasImage = true;
      parts.push({
        type: 'image_url',
        image_url: {url: part.image_url.url},
      });
    } else {
      unsupported('non-text content parts');
    }
  }
  if (hasImage) {
    return parts;
  }
  return parts.map(part => part.text as string).join('');
}

function toMessages(messages: unknown): RNLlamaOAICompatibleMessage[] {
  if (!Array.isArray(messages) || messages.length === 0) {
    invalid('messages must be a non-empty array');
  }
  return messages.map(message => {
    if (!isObject(message) || !ROLES.has(message.role as string)) {
      invalid('each message needs a role of system, user, assistant, or tool');
    }
    const role = message.role as string;
    const hasToolCalls =
      role === 'assistant' &&
      Array.isArray(message.tool_calls) &&
      message.tool_calls.length > 0;
    const out: Record<string, unknown> = {
      role,
      content: messageContent(message.content, hasToolCalls || role === 'tool'),
    };
    if (typeof message.name === 'string' && message.name.length > 0) {
      out.name = message.name;
    }
    if (hasToolCalls) {
      out.tool_calls = normalizeIncomingToolCalls(message.tool_calls);
    }
    if (
      typeof message.reasoning_content === 'string' &&
      message.reasoning_content.length > 0
    ) {
      out.reasoning_content = message.reasoning_content;
    }
    if (role === 'tool') {
      if (typeof message.tool_call_id === 'string') {
        out.tool_call_id = message.tool_call_id;
      }
    }
    return out as RNLlamaOAICompatibleMessage;
  });
}

function finiteOrAbsent(body: Json, name: string): number | undefined {
  const value = body[name];
  if (!isPresent(value)) {
    return undefined;
  }
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    invalid(`${name} must be a number`);
  }
  return value;
}

function maxTokens(body: Json): number {
  const requested =
    finiteOrAbsent(body, 'max_completion_tokens') ??
    finiteOrAbsent(body, 'max_tokens');
  if (requested === undefined || requested <= 0) {
    return DEFAULT_MAX_TOKENS;
  }
  return Math.min(MAX_TOKENS_LIMIT, Math.max(1, Math.floor(requested)));
}

function clientStop(stop: unknown): string[] | undefined {
  if (!isPresent(stop)) {
    return undefined;
  }
  const requested = typeof stop === 'string' ? [stop] : stop;
  if (
    !Array.isArray(requested) ||
    requested.some(word => typeof word !== 'string')
  ) {
    invalid('stop must be a string or an array of strings');
  }
  return requested as string[];
}

function sampling(body: Json): Partial<CompletionParams> {
  const fields: Json = {};
  for (const [name, key] of SAMPLING_FIELDS) {
    const value = finiteOrAbsent(body, name);
    if (value !== undefined) {
      fields[key] = value;
    }
  }
  return fields as Partial<CompletionParams>;
}

function requestedThinking(body: Json): boolean | undefined {
  const kwargs = body.chat_template_kwargs;
  if (isObject(kwargs) && typeof kwargs.enable_thinking === 'boolean') {
    return kwargs.enable_thinking;
  }
  return undefined;
}

/**
 * Checks an OpenAI chat-completion body without reading any app state.
 * Supports OpenAI function calling (`tools`, `tool_choice`, `role: 'tool'`,
 * assistant `tool_calls`), multimodal `image_url` parts, and streaming.
 */
export function validateChatRequest(body: unknown): ValidatedChatRequest {
  try {
    if (!isObject(body)) {
      invalid('request body must be a JSON object');
    }
    rejectUnsupported(body);
    const streamOptions = body.stream_options;
    const tools = validateTools(body.tools);
    const toolChoice = validateToolChoice(body.tool_choice);
    const parallelToolCalls =
      typeof body.parallel_tool_calls === 'boolean'
        ? body.parallel_tool_calls
        : undefined;
    return {
      ok: true,
      request: {
        messages: toMessages(body.messages),
        nPredict: maxTokens(body),
        stop: clientStop(body.stop),
        sampling: sampling(body),
        responseFormat: isObject(body.response_format)
          ? (body.response_format as CompletionParams['response_format'])
          : undefined,
        enableThinking: requestedThinking(body),
        tools,
        toolChoice,
        parallelToolCalls,
        stream: body.stream === true,
        includeUsage:
          isObject(streamOptions) && streamOptions.include_usage === true,
      },
    };
  } catch (error) {
    if (error instanceof RequestError) {
      return {
        ok: false,
        error: {
          status: 400,
          message: error.message,
          type: 'invalid_request_error',
          code: error.code,
        },
      };
    }
    throw error;
  }
}

export function buildChatParams(
  chat: ValidatedChat,
  base: CompletionParams,
  stopWords: string[] = [],
): ApiCompletionParams {
  const params: CompletionParams = {
    ...base,
    messages: chat.messages,
    n_predict: chat.nPredict,
    stop: chat.stop ? [...new Set([...stopWords, ...chat.stop])] : stopWords,
    ...chat.sampling,
  };
  if (chat.responseFormat) {
    params.response_format = chat.responseFormat;
  }
  const enableThinking = chat.enableThinking ?? base.enable_thinking;

  const apiParams = toApiCompletionParams(params);
  apiParams.reasoning_format = 'auto';
  (apiParams as Record<string, unknown>).cache_prompt = true;
  if (chat.tools && chat.tools.length > 0 && chat.toolChoice !== 'none') {
    (apiParams as Record<string, unknown>).tools = chat.tools;
    (apiParams as Record<string, unknown>).tool_choice =
      chat.toolChoice ?? 'auto';
    (apiParams as Record<string, unknown>).jinja = true;
    if (chat.parallelToolCalls !== undefined) {
      (apiParams as Record<string, unknown>).parallel_tool_calls =
        chat.parallelToolCalls;
    }
  }
  if (enableThinking !== undefined) {
    apiParams.enable_thinking = enableThinking;
    apiParams.chat_template_kwargs = {
      ...apiParams.chat_template_kwargs,
      enable_thinking: enableThinking,
    };
  }
  return apiParams;
}

export interface CompletionIds {
  id: string;
  /** Unix seconds at request start. */
  created: number;
  model: string;
}

export function newCompletionIds(
  model: string,
  now: number = Date.now(),
): CompletionIds {
  const random = Math.random().toString(36).slice(2, 14);
  return {id: `chatcmpl-${random}`, created: Math.floor(now / 1000), model};
}

export function normalizeToolCalls(
  raw: ToolCall[] | undefined,
  seed: string,
): OpenAIToolCall[] {
  if (!raw || raw.length === 0) {
    return [];
  }
  return raw.map((tc, index) => {
    const rawArgs = tc.function?.arguments;
    const args =
      typeof rawArgs === 'string' ? rawArgs : JSON.stringify(rawArgs ?? {});
    return {
      id:
        typeof tc.id === 'string' && tc.id.length > 0
          ? tc.id
          : `call_${seed}_${index}`,
      type: 'function',
      function: {
        name: tc.function?.name ?? '',
        arguments: args,
      },
    };
  });
}

export function finishReason(
  result: CompletionResult,
): 'tool_calls' | 'length' | 'stop' {
  if (result.tool_calls && result.tool_calls.length > 0) {
    return 'tool_calls';
  }
  return result.stopped_limit || result.context_full ? 'length' : 'stop';
}

export function usageOf(result: CompletionResult) {
  const promptTokens = result.tokens_evaluated ?? 0;
  const completionTokens = result.tokens_predicted ?? 0;
  return {
    prompt_tokens: promptTokens,
    completion_tokens: completionTokens,
    total_tokens: promptTokens + completionTokens,
  };
}

export function toCompletion(result: CompletionResult, ids: CompletionIds) {
  const toolCalls = normalizeToolCalls(result.tool_calls, ids.id);
  const rawContent = result.content ?? result.text ?? '';
  return {
    id: ids.id,
    object: 'chat.completion',
    created: ids.created,
    model: ids.model,
    choices: [
      {
        index: 0,
        message: {
          role: 'assistant',
          content: toolCalls.length > 0 && rawContent.length === 0 ? null : rawContent,
          ...(toolCalls.length > 0 ? {tool_calls: toolCalls} : {}),
          ...(result.reasoning_content
            ? {reasoning_content: result.reasoning_content}
            : {}),
        },
        finish_reason: finishReason(result),
      },
    ],
    usage: usageOf(result),
  };
}

export interface ChunkDelta {
  role?: 'assistant';
  content?: string | null;
  reasoning_content?: string;
  tool_calls?: OpenAIToolCallDelta[];
}

export function toChunk(delta: ChunkDelta, ids: CompletionIds) {
  return {
    id: ids.id,
    object: 'chat.completion.chunk',
    created: ids.created,
    model: ids.model,
    choices: [{index: 0, delta, finish_reason: null}],
  };
}

export function toFinalChunk(
  result: CompletionResult,
  ids: CompletionIds,
  includeUsage: boolean,
) {
  return {
    id: ids.id,
    object: 'chat.completion.chunk',
    created: ids.created,
    model: ids.model,
    choices: [{index: 0, delta: {}, finish_reason: finishReason(result)}],
    ...(includeUsage ? {usage: usageOf(result)} : {}),
  };
}

export function errorBody(error: Omit<WireError, 'status'>) {
  return {
    error: {message: error.message, type: error.type, code: error.code},
  };
}
