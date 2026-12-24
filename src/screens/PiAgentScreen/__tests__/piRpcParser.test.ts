import {
  exportSessionToHtml,
  parsePiRpcLine,
  stripAnsi,
} from '../piRpcParser';

describe('piRpcParser', () => {
  it('parses text and thinking deltas', () => {
    expect(
      parsePiRpcLine(
        JSON.stringify({
          type: 'message_update',
          assistantMessageEvent: {type: 'text_delta', delta: 'Hi'},
        }),
      ),
    ).toEqual({kind: 'text_delta', delta: 'Hi'});
    expect(
      parsePiRpcLine(
        JSON.stringify({
          type: 'message_update',
          assistantMessageEvent: {type: 'thinking_delta', delta: '...'},
        }),
      ),
    ).toEqual({kind: 'thinking_delta', delta: '...'});
  });

  it('parses tool execution lifecycle and diff extraction', () => {
    const start = parsePiRpcLine(
      JSON.stringify({
        type: 'tool_execution_start',
        toolCallId: 't1',
        toolName: 'edit',
        args: {path: 'README.md'},
      }),
    );
    expect(start).toMatchObject({kind: 'tool_start', toolName: 'edit'});

    const end = parsePiRpcLine(
      JSON.stringify({
        type: 'tool_execution_end',
        toolCallId: 't1',
        toolName: 'edit',
        isError: false,
        result: {
          content: [{type: 'text', text: 'Updated README.md'}],
          details: {diff: '-old\n+new'},
        },
      }),
    );
    expect(end).toEqual({
      kind: 'tool_end',
      toolCallId: 't1',
      toolName: 'edit',
      output: 'Updated README.md',
      isError: false,
      diff: '-old\n+new',
    });
  });

  it('strips ANSI escape sequences cleanly', () => {
    expect(stripAnsi('\x1b[32mOK\x1b[0m\r\n')).toBe('OK\n');
  });

  it('exports session HTML with Jarvis attribution', () => {
    const html = exportSessionToHtml('demo', [
      {role: 'user', text: 'hello <world>'},
    ]);
    expect(html).toContain('hello &lt;world&gt;');
    expect(html).toContain('Created by Kanhaiya Mishra');
  });
});
