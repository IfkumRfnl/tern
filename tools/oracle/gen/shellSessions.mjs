// Shell sessions: which values arrive. The shell shows every value at once, T3 holds nothing there.
import { shellItem } from '../lib/load.mjs';
import * as E from './entities.mjs';
import { SYNCHRONIZED, rawUnchecked } from './server.mjs';

const EACH = { check: true };
const raw = (value) => JSON.stringify(shellItem.encode(shellItem.decode(value)));
const snapshot = (sequence, parts = {}, roots) => raw({ kind: 'snapshot', snapshot: { schemaVersion: 2, snapshotSequence: sequence, threads: [], archivedThreads: [],
  projects: [], ...parts }, ...(roots === undefined ? {} : { resolvedRepositoryIdentityRoots: roots }) });
const updated = (sequence, thread, location = 'active') => raw({ kind: 'thread.updated', sequence, location, thread });
const removed = (sequence, threadId, location = 'active') => raw({ kind: 'thread.removed', sequence, location, threadId });
const projectUpdated = (sequence, project) => raw({ kind: 'project.updated', sequence, project });
const projectRemoved = (sequence, projectId) => raw({ kind: 'project.removed', sequence, projectId });

const FULL = E.shellThread('thread-full', {
  linkedPullRequest: null, activeProviderThreadId: 'pt-1', latestRunId: 'run-1', latestRunRequestedAt: E.at(1), latestRunStartedAt: E.at(2),
  latestRunCompletedAt: null, latestRunStopRequested: true, latestRunBackgroundWake: true, activeRunId: 'run-1', activityRunStartedAt: E.at(2),
  activityRunStatus: 'running', blockedOnThreadWait: true, status: 'running', lastError: 'broke', lastErrorClass: 'usage_limit', lastErrorCode: '429',
  usageLimitResetAt: E.at(90), pendingRuntimeRequest: { id: 'request-1', kind: 'user_input', createdAt: E.at(3), blocking: false, userOnly: true },
  pendingGuestMessageCount: 2, latestVisibleMessage: { id: 'm', role: 'assistant', text: 'Last', updatedAt: E.at(4) }, latestUserMessageAt: E.at(5),
  latestUserAuthoredMessageAt: E.at(5), hasActionableProposedPlan: true, pendingBackgroundTasks: [{ taskId: 't', kind: 'command', description: 'Server' },
    { taskId: 'u', kind: 'subagent', childThreadId: 'child' }], providerInstanceHistory: ['ternFake', 'ternOther'], goal: { objective: 'Ship', status: 'active' },
  itemCount: 12, visibleItemCount: 7, settledOverride: 'active', unsettledAt: E.at(6), snoozedUntil: E.at(99), snoozedAt: E.at(7),
  limitRecovery: { runId: 'run-1', resetAt: E.at(90), autoResume: true }, pinnedAt: E.at(8), pinOrderKey: 'a0', activeOrderKey: 'b0', autoSettleDisabledAt: E.at(9),
  tags: ['x'], lastVisitedAt: E.at(10), opens: { openedAt: 1, score: 1, picks: [] }, titleRegeneration: { requestId: 'cmd-1', startedAt: E.at(11) },
  lineage: { parentThreadId: 'thread-a', relationshipToParent: 'subagent', rootThreadId: 'thread-a', sideChat: false }, delegatedFrom: { environmentId: 'environment-2', threadId: 'x', title: 'X' },
});

const base = () => ({ threads: ['a', 'b', 'c'].map((id) => E.shellThread(`thread-${id}`)), projects: ['one', 'two'].map((id) => E.project(id)),
  archivedThreads: [E.shellThread('thread-archived', { archivedAt: E.at(1) })] });

export const SHELL_SESSIONS = {
  enrichment: async (rec) => {
    rec.note('the second snapshot has no threads and only adds repository identities');
    await rec.value(snapshot(10, base()), EACH);
    await rec.value(snapshot(10, { projects: [E.project('one', { repositoryIdentity: E.identity('one') }), E.project('two')] }, ['/work/one', '/work/two']), EACH);
    await rec.value(SYNCHRONIZED);
    rec.note('a resolved root takes null too; a root that was not resolved keeps what it has');
    await rec.value(snapshot(11, { projects: [E.project('one'), E.project('two', { repositoryIdentity: E.identity('two') })] }, ['/work/two']), EACH);
    await rec.value(snapshot(11, { projects: [E.project('one'), E.project('two', { title: 'Renamed, must not show' })] }, ['/work/one']), EACH);
    rec.note('a project that moved or is not known is not touched');
    await rec.value(snapshot(12, { projects: [E.project('two', { workspaceRoot: '/elsewhere', repositoryIdentity: E.identity('x') }), E.project('three', { repositoryIdentity: E.identity('three') })] }, ['/elsewhere', '/work/three']), EACH);
    await rec.value(snapshot(50, {}, []), EACH);
    await rec.value(updated(13, E.shellThread('thread-a', { title: 'Cursor did not move' })), EACH);
  },
  'identity-kept': async (rec) => {
    const known = { projects: [E.project('one', { repositoryIdentity: E.identity('one') }), E.project('two')], threads: [E.shellThread('thread-a')] };
    await rec.value(snapshot(10, known), EACH);
    await rec.value(SYNCHRONIZED);
    rec.note('updates without an identity keep the one known for the same folder');
    await rec.value(projectUpdated(11, E.project('one', { title: 'Renamed' })), EACH);
    await rec.value(projectUpdated(12, E.project('one', { workspaceRoot: '/work/moved' })), EACH);
    await rec.value(projectUpdated(13, E.project('two', { repositoryIdentity: E.identity('two') })), EACH);
    await rec.value(snapshot(20, { projects: [E.project('two'), E.project('four')], threads: [E.shellThread('thread-z')] }), EACH);
    await rec.value(projectUpdated(21, E.project('five', { scripts: [], faviconPath: 'f.ico', pinnedAt: E.at(1), archivedAt: E.at(2), hasCustomTitle: true, defaultModelSelection: E.SELECTION })), EACH);
    await rec.value(projectRemoved(22, 'two'), EACH);
    await rec.value(projectRemoved(23, 'not-there'), EACH);
  },
  rows: async (rec) => {
    await rec.value(snapshot(10, { ...base(), threads: [...base().threads, FULL] }), EACH);
    await rec.value(SYNCHRONIZED);
    await rec.value(updated(11, E.shellThread('thread-new')), EACH);
    await rec.value(updated(12, E.shellThread('thread-a', { title: 'Whole row', status: 'running', latestRunId: 'r', activeRunId: 'r' })), EACH);
    await rec.value(updated(13, E.shellThread('thread-a', { title: 'Whole row', status: 'running', latestRunId: 'r', activeRunId: 'r' })), EACH);
    await rec.value(updated(14, { ...FULL, pendingRuntimeRequest: null, pendingBackgroundTasks: [], goal: null, tags: [], titleRegeneration: null }), EACH);
    rec.note('archive, remove, remove again, come back');
    await rec.value(updated(15, E.shellThread('thread-b', { archivedAt: E.at(15) }), 'archive'), EACH);
    await rec.value(removed(16, 'thread-c'), EACH);
    await rec.value(removed(17, 'thread-c', 'archive'), EACH);
    await rec.value(updated(18, E.shellThread('thread-c', { title: 'Back' })), EACH);
    await rec.value(removed(19, 'not-there'), EACH);
  },
  sequences: async (rec) => {
    await rec.value(snapshot(10, base()), EACH);
    await rec.value(SYNCHRONIZED);
    rec.note('repeated and older sequences change nothing; gaps are normal');
    await rec.value(updated(20, E.shellThread('thread-a', { title: 'Twenty' })), EACH);
    await rec.value(updated(20, E.shellThread('thread-a', { title: 'Twenty again' })), EACH);
    await rec.value(removed(19, 'thread-a'), EACH);
    await rec.value(projectRemoved(10, 'one'), EACH);
    await rec.value(updated(500, E.shellThread('thread-a', { title: 'Five hundred' })), EACH);
    await rec.value(projectRemoved(499, 'one'), EACH);
  },
  'before-snapshot': async (rec) => {
    rec.note('changes before any snapshot are dropped');
    rec.check();
    await rec.value(updated(5, E.shellThread('thread-a')), EACH);
    await rec.value(SYNCHRONIZED);
    await rec.value(snapshot(10, base()), EACH);
    await rec.value(updated(9, E.shellThread('thread-a', { title: 'Old' })), EACH);
    await rec.value(updated(11, E.shellThread('thread-a', { title: 'New' })), EACH);
  },
  reset: async (rec) => {
    rec.note('a full snapshot replaces rows, projects and cursor, even with a lower sequence');
    await rec.value(snapshot(100, { ...base(), olderSettled: { before: E.at(0), asOfSequence: 100, counts: [{ projectId: E.PROJECT, count: 35 }] } }), EACH);
    await rec.value(SYNCHRONIZED);
    await rec.value(updated(120, E.shellThread('thread-a', { title: 'Later' })), EACH);
    await rec.value(snapshot(90, { threads: [E.shellThread('thread-reset')], projects: [] }), EACH);
    await rec.value(updated(91, E.shellThread('thread-reset', { title: 'After the reset' })), EACH);
    await rec.value(snapshot(200, {}), EACH);
  },
  resume: async (rec) => {
    await rec.value(snapshot(10, base()), EACH);
    await rec.value(SYNCHRONIZED);
    await rec.resubscribe();
    rec.note('the rows stay on screen while the shell catches up');
    rec.check();
    await rec.value(updated(8, E.shellThread('thread-a', { title: 'Seen' })), EACH);
    await rec.value(updated(11, E.shellThread('thread-a', { title: 'Missed' })), EACH);
    await rec.value(SYNCHRONIZED);
    await rec.resubscribe();
    await rec.value(snapshot(30, { threads: [E.shellThread('thread-only')], projects: [E.project('one')] }), EACH);
    await rec.value(snapshot(30, { projects: [E.project('one', { repositoryIdentity: E.identity('one') })] }, ['/work/one']), EACH);
    await rec.value(SYNCHRONIZED);
    await rec.late(updated(31, E.shellThread('thread-late')));
  },
  many: async (rec) => {
    rec.note('a burst over many rows');
    const threads = Array.from({ length: 60 }, (_, i) => E.shellThread(`thread-${String(i).padStart(3, '0')}`));
    await rec.value(snapshot(1000, { threads, projects: [E.project('one')] }));
    await rec.value(SYNCHRONIZED);
    for (let i = 0; i < 120; i++) {
      const id = `thread-${String((i * 37) % 60).padStart(3, '0')}`;
      const sequence = 1001 + i * 2;
      if (i % 11 === 5) await rec.value(removed(sequence, id));
      else if (i % 13 === 7) await rec.value(updated(sequence, E.shellThread(id, { archivedAt: E.at(i) }), 'archive'));
      else await rec.value(updated(sequence, E.shellThread(id, { title: `Step ${i}`, status: i % 2 ? 'running' : 'completed', updatedAt: E.at(i) })));
    }
  },
  'unknown-keys': async (rec) => {
    const value = JSON.parse(snapshot(10, base()));
    value.extra = 1; value.snapshot.extra = [1]; value.snapshot.threads[0].extra = { id: 1 }; value.snapshot.projects[0].extra = true;
    await rec.value(rawUnchecked(value), EACH);
    await rec.value(SYNCHRONIZED);
    const change = JSON.parse(updated(11, FULL));
    change.extra = 'x'; change.thread.extra = null; change.thread.pendingRuntimeRequest.extra = 2;
    await rec.value(rawUnchecked(change), EACH);
  },
};

/** T3 answers snapshot-required by subscribing again itself, so the new subscription is already open. */
export async function snapshotRequired(rec) {
  await rec.value(snapshot(10, base()), EACH);
  await rec.value(SYNCHRONIZED);
  await rec.resubscribe();
  rec.note('the server cannot replay: the rows stay, a new subscription brings a snapshot');
  await rec.value('{"kind":"snapshot-required"}', EACH);
  rec.adoptSubscription();
  await rec.value(snapshot(40, { threads: [E.shellThread('thread-fresh')], projects: [E.project('one')] }), EACH);
  await rec.value(SYNCHRONIZED);
}
