// Puts the databases that T3's own replay tests leave (one per recorded session) into the database of one T3 server that
// does not run, so that both apps show the same recorded chats. Projections only, as T3's sqlite-fixtures.md allows for looks.
// Usage: node merge.mjs <replay dir> <statev2.sqlite> <projects dir>
import { execFileSync } from 'node:child_process';
import { mkdirSync, readdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';

const [from, into, projectsDir] = process.argv.slice(2);
const out = new DatabaseSync(into, { timeout: 5000 });
const columns = (db, table) => db.prepare(`PRAGMA table_info("${table}")`).all().map((c) => c.name);
const PROJECTS = { claudeAgent: 'Claude sessions', codex: 'Codex sessions', other: 'Other agents' };
const now = Date.now();
const iso = (ms) => new Date(ms).toISOString();

const model = JSON.stringify({ instanceId: 'codex', model: 'gpt-5.4' });
for (const [key, title] of Object.entries(PROJECTS)) {
  const root = join(projectsDir, key);
  mkdirSync(root, { recursive: true });
  writeFileSync(join(root, 'README.md'), `# ${title}\n\nRecorded by T3's own tests.\n`);
  const git = (...a) => execFileSync('git', ['-c', 'user.name=Sandbox', '-c', 'user.email=sandbox@example.invalid', ...a], { cwd: root, stdio: 'ignore' });
  git('init', '-b', 'main'); git('add', '-A');
  try { git('commit', '-m', 'Start'); } catch {}
  out.prepare(`INSERT OR REPLACE INTO projection_projects (project_id, title, workspace_root, default_model_selection_json, scripts_json, created_at, updated_at, deleted_at)
    VALUES (?, ?, ?, ?, '[]', ?, ?, NULL)`).run(`recorded-${key}`, title, root, model, iso(now - 9e8), iso(now));
}

const files = readdirSync(from).filter((f) => f.endsWith('.sqlite')).sort();
out.exec('BEGIN IMMEDIATE');
let threads = 0;
for (const [index, file] of files.entries()) {
  const [name, driver] = file.replace('.sqlite', '').split('--');
  const project = `recorded-${driver in PROJECTS ? driver : 'other'}`;
  const db = new DatabaseSync(join(from, file), { readOnly: true });
  const tables = db.prepare("SELECT name FROM sqlite_schema WHERE type='table' AND (name LIKE 'orchestration_v2_projection_%' OR name = 'orchestration_v2_turn_item_positions')").all()
    .map((t) => t.name).filter((t) => t !== 'orchestration_v2_projection_metadata');
  const rows = tables.map((t) => [t, db.prepare(`SELECT * FROM "${t}"`).all()]);
  // The same recording of two providers has the same ids: each gets the file's own mark, wherever the whole string is one.
  const ids = new Set();
  for (const [, list] of rows) for (const row of list) for (const [c, v] of Object.entries(row)) {
    if (typeof v === 'string' && c.endsWith('_id') && !/^(provider_instance_id|project_id)$/.test(c) && v.length > 6) ids.add(v);
  }
  // Times are ms after 1970 in the recordings: a ms becomes half a second, and every session is a while before the next.
  const start = now - (index + 1) * 11 * 60000;
  const value = (v) => {
    if (typeof v !== 'string') return v;
    if (ids.has(v)) return `${v}~${index}`;
    if (v.startsWith('project:fixture:')) return project;
    if (v.startsWith('1970-01-01T')) return iso(start + Math.min(Date.parse(v) * 500, 10 * 60000));
    if (v.startsWith('Replay fixture: ')) return `${name.replaceAll('_', ' ')} · ${driver}`;
    return v;
  };
  const deep = (v) => Array.isArray(v) ? v.map(deep) : v && typeof v === 'object' ? Object.fromEntries(Object.entries(v).map(([k, x]) => [value(k), deep(x)])) : value(v);
  for (const [table, list] of rows) {
    if (!list.length) continue;
    const has = new Set(columns(out, table));
    if (!has.size) continue;
    const names = Object.keys(list[0]).filter((c) => has.has(c));
    const put = out.prepare(`INSERT OR REPLACE INTO "${table}" (${names.map((c) => `"${c}"`).join(',')}) VALUES (${names.map(() => '?').join(',')})`);
    for (const row of list) put.run(...names.map((c) => c.endsWith('_json') && row[c] ? JSON.stringify(deep(JSON.parse(row[c]))) : value(row[c])));
    if (table === 'orchestration_v2_projection_threads') threads += list.length;
  }
  db.close();
}
out.exec('COMMIT');
console.log(`${files.length} recordings, ${threads} threads`);
