// node --test tools/sandbox/scene-patch.test.mjs
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { goalAfter, makePatcher } from './scene-patch.mjs';
import { FrameReader, frame, MessageReader } from './wsframes.mjs';

const NODE = 'node:delegated-task:cmd-1';
const CHILD = 'thread:delegated-task:cmd-1';
const scenes = () => ({
  subagents: { [NODE]: { driver: 'codex', model: 'gpt-5.6-luna', childThreadId: CHILD } },
  goals: { 'thread-g': { objective: 'Tidy the docs', status: 'paused', checks: 3 } },
});

test('a named subagent record becomes Codex, model and all; its instance stays', () => {
  const record = { id: NODE, driver: 'acpRegistry', providerInstanceId: 'ternFake', model: 'tern-fast', modelSelection: { instanceId: 'ternFake', model: 'tern-fast' }, status: 'running' };
  assert.equal(makePatcher(scenes())({ projection: { subagents: [record] } }), true);
  assert.deepEqual([record.driver, record.model, record.modelSelection, record.providerInstanceId], ['codex', 'gpt-5.6-luna', { instanceId: 'ternFake', model: 'gpt-5.6-luna' }, 'ternFake']);
});

test('a subagent item with compact ids is found through the ids table, and by its child thread', () => {
  const page = { ids: ['x', NODE, CHILD], items: [{ id: 0, item: { type: 'subagent', subagentId: 1, driver: 'acpRegistry' } }, { id: 0, driver: 'acpRegistry', childThreadId: 2 }] };
  assert.equal(makePatcher(scenes())(page), true);
  assert.equal(page.items[0].item.driver, 'codex');
  assert.equal(page.items[1].driver, 'codex');
});

test('a named message and its item come from an agent\'s thread, others stay the user\'s', () => {
  const page = { ids: ['m-1', 'm-2'], items: [{ id: 'i', item: { type: 'user_message', messageId: 0, createdBy: 'user' } }, { item: { messageId: 1, createdBy: 'user' } }], messages: [{ id: 0, createdBy: 'user' }] };
  assert.equal(makePatcher({ senders: { 'm-1': 'thread-s' } })(page), true);
  assert.deepEqual([page.items[0].item, page.messages[0]].map((m) => [m.createdBy, m.senderThreadId]), [['agent', 'thread-s'], ['agent', 'thread-s']]);
  assert.equal(page.items[1].item.createdBy, 'user');
});

test('what the scenes do not name is left alone, and said to be unchanged', () => {
  const value = { subagents: [{ id: 'node:other', driver: 'acpRegistry', model: 'tern-fast' }], thread: { id: 'thread-g', title: 'T' } };
  const before = JSON.stringify(value);
  assert.equal(makePatcher(scenes())(value), false);
  assert.equal(JSON.stringify(value), before);
});

test('the goal goes on the provider threads and the summary row, not on the thread record', () => {
  const value = {
    thread: { id: 'thread-g', title: 'T' },
    providerThreads: [{ id: 'pt-1', appThreadId: 'thread-g', nativeThreadRef: null, goal: null }, { id: 'pt-2', appThreadId: 'thread-h', nativeThreadRef: null, goal: null }],
    threads: [{ id: 'thread-g', itemCount: 4, latestUserMessageAt: null }],
  };
  assert.equal(makePatcher(scenes())(value), true);
  assert.equal(value.providerThreads[0].goal.status, 'paused');
  assert.equal(value.providerThreads[1].goal, null);
  assert.equal(value.threads[0].goal.objective, 'Tidy the docs');
  assert.equal('goal' in value.thread, false);
});

test('a patch that changes nothing the second time says so', () => {
  const patch = makePatcher(scenes());
  const value = { threads: [{ id: 'thread-g', itemCount: 4, latestUserMessageAt: null }] };
  assert.equal(patch(value), true);
  assert.equal(patch(value), false);
});

test('/goal messages, as T3 reads them (parseGoalCommand)', () => {
  const goal = { objective: 'Tidy the docs', status: 'paused' };
  assert.equal(goalAfter(goal, '/goal clear'), null);
  assert.equal(goalAfter(goal, ' /goal resume ').status, 'active');
  assert.equal(goalAfter({ ...goal, status: 'active' }, '/goal pause').status, 'paused');
  assert.equal(goalAfter(goal, '/goal Chart the reef').objective, 'Chart the reef');
  assert.equal(goalAfter(goal, '/goal'), undefined);
  assert.equal(goalAfter(goal, 'please /goal clear'), undefined);
  assert.equal(goalAfter(null, '/goal resume'), undefined);
});

test('frames of every length class come back whole; a masked frame is unmasked', () => {
  for (const size of [0, 125, 126, 65535, 65536, 300000]) {
    const payload = Buffer.alloc(size, 0x61);
    const got = [];
    const reader = new FrameReader((f) => got.push(f));
    const bytes = frame(1, payload);
    reader.push(bytes.subarray(0, 3));
    reader.push(bytes.subarray(3));
    assert.equal(got.length, 1);
    assert.equal(got[0].payload.length, size);
    assert.deepEqual(got[0].raw, bytes);
  }
  const mask = Buffer.from([1, 2, 3, 4]);
  const text = Buffer.from('hello');
  const masked = Buffer.concat([Buffer.from([0x81, 0x80 | text.length]), mask, Buffer.from(text.map((b, i) => b ^ mask[i & 3]))]);
  const got = [];
  new FrameReader((f) => got.push(f)).push(masked);
  assert.equal(got[0].payload.toString(), 'hello');
});

test('fragments join into one message; a ping between them goes on its own', () => {
  const messages = [];
  const controls = [];
  const reader = new MessageReader((m) => messages.push(m), (f) => controls.push(f.opcode));
  reader.push(Buffer.concat([frame(1, Buffer.from('ab'), false), frame(9, Buffer.alloc(0)), frame(0, Buffer.from('cd'))]));
  assert.deepEqual(controls, [9]);
  assert.equal(messages.length, 1);
  assert.equal(messages[0].data.toString(), 'abcd');
});

test('a named summary row joins its group, and the configuration turns the beta on', () => {
  const group = { id: 'pier-work', name: 'Pier work' };
  const patch = makePatcher({ ...scenes(), groups: { 'thread-g': group } });
  const row = { id: 'thread-g', itemCount: 3, latestUserMessageAt: null };
  const other = { id: 'thread-h', itemCount: 1, latestUserMessageAt: null };
  const config = { environment: { environmentId: 'e', capabilities: { issues: true } }, settings: { fastWorktreeCheckout: false } };
  assert.equal(patch({ threads: [row, other], config }), true);
  assert.deepEqual([row.group, other.group], [group, undefined]);
  assert.deepEqual([config.environment.capabilities.threadGroups, config.settings.threadGroupsEnabled], [true, true]);
  const bare = { settings: { fastWorktreeCheckout: false } };
  assert.equal(makePatcher(scenes())(bare), false, 'without groups nothing changes');
});
