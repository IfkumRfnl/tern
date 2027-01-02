// The fake agent's way to T3's own MCP server, which T3 names in `session/new`. Only the server on this computer is called.

/** `call(tool, input)` answers with the tool's result. The address and its token stay in here. */
export function mcpCaller(servers) {
  const given = (servers ?? []).find((s) => s.name === 't3-code');
  const env = Object.fromEntries((given?.env ?? []).map((e) => [e.name, e.value]));
  // Over HTTP, or as the command of a bridge that is told the same two things.
  const url = given?.url ?? env.T3_ACP_MCP_ENDPOINT;
  const headers = given?.url ? Object.fromEntries((given.headers ?? []).map((h) => [h.name, h.value])) : { authorization: env.T3_ACP_MCP_AUTHORIZATION };
  let session;
  let next = 1;
  const post = async (body) => {
    const res = await fetch(url, { method: 'POST', body: JSON.stringify({ jsonrpc: '2.0', ...body }), headers: {
      'content-type': 'application/json', accept: 'application/json, text/event-stream',
      ...headers, ...(session ? { 'mcp-session-id': session } : {}) } });
    session = res.headers.get('mcp-session-id') ?? session;
    const text = await res.text();
    if (!res.ok) throw new Error(`mcp ${body.method}: ${res.status}`);
    if (body.id === undefined) return undefined;
    const lines = text.trimStart().startsWith('{') ? [text] : text.split('\n').filter((l) => l.startsWith('data:')).map((l) => l.slice(5));
    const reply = lines.map((l) => JSON.parse(l)).flat().find((m) => m.id === body.id);
    if (!reply || reply.error) throw new Error(`mcp ${body.method}: ${reply?.error?.message ?? 'no answer'}`);
    return reply.result;
  };
  let ready;
  return async (name, input) => {
    if (!url || !['127.0.0.1', 'localhost'].includes(new URL(url).hostname)) throw new Error('no T3 tools here');
    ready ??= post({ id: next++, method: 'initialize', params: { protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'tern-fake-agent', version: '1' } } })
      .then(() => post({ method: 'notifications/initialized' }));
    await ready;
    return post({ id: next++, method: 'tools/call', params: { name, arguments: input } });
  };
}
