import { keyFile } from '../run/types';

export type RunMark = 'running' | 'waiting';

/**
 * The tree's marks for a run's rows still to finish, by workspace path: each test by its key
 * (`scenarios/<file>` or `scenarios/<file>#<case>`), and a group file by its file too, where a running
 * case wins over a waiting one.
 */
export function runMarks(rows: ReadonlyArray<{ name: string; state: string }>): Map<string, RunMark> {
  const marks = new Map<string, RunMark>();
  for (const row of rows) {
    if (row.state !== 'running' && row.state !== 'waiting') continue;
    const state: RunMark = row.state;
    marks.set(`scenarios/${row.name}`, state);
    const file = `scenarios/${keyFile(row.name)}`;
    if (marks.get(file) !== 'running') {
      marks.set(file, state);
    }
  }
  return marks;
}
