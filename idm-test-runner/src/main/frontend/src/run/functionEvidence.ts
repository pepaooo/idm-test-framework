import { seconds } from './copyFinding';
import type { FunctionEvidence } from './types';

/** A value as JSON on one line; the server masked it. */
function json(value: unknown): string {
  try {
    return JSON.stringify(value) ?? String(value);
  } catch {
    return String(value);
  }
}

/**
 * One library call as plain text, in the shape the HTML report shows it (EvidenceHtml): the function,
 * its file and how long it took (or that it timed out, or failed), then the arguments, the result, what
 * it logged, and the error with the library file and line. Already masked.
 */
export function functionCallText(call: FunctionEvidence): string {
  const took = seconds(call.durationMillis ?? 0);
  const state = call.timedOut ? `timed out after ${took}` : `${took}${call.error ? ' · failed' : ''}`;
  const lines = [[call.function, call.file, state].filter(Boolean).join(' · ')];
  if (call.args?.length) {
    lines.push(`args: ${json(call.args)}`);
  }
  if (call.result !== null && call.result !== undefined) {
    lines.push(`result: ${json(call.result)}`);
  }
  if (call.log) {
    lines.push('log:', call.log.replace(/\r?\n$/, ''));
  }
  if (call.error) {
    lines.push(`error: ${call.error}`);
    if (call.location) {
      lines.push(`at ${call.location}`);
    }
  }
  return lines.join('\n');
}

/**
 * The library calls a step's action fields made before it ran, each as *field ← expression as written*
 * followed by the call, indented: `dn ← js:{ … nextEmployeeId(…) }`. Empty when there were none.
 */
export function fieldCallsText(calls: readonly FunctionEvidence[] | undefined): string {
  return (calls ?? [])
    .map((call) =>
      [`${call.field ?? ''} ← ${call.expression ?? ''}`, ...functionCallText(call).split('\n').map((line) => `  ${line}`)].join('\n'),
    )
    .join('\n');
}
