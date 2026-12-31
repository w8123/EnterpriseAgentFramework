const RESERVED = new Set([
  'input', 'message', 'params', 'sys', 'env', 'conversation', 'nodeOutput', 'lastOutput',
  'previousOutput', 'route', 'lastRoute', 'var',
]);
const OPERATORS = new Set([
  'set', 'clear', 'append', 'extend', 'increment', 'decrement', 'multiply', 'divide',
]);

function isObject(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

export function variableTarget(raw: unknown): string {
  if (typeof raw !== 'string') throw new Error('VARIABLE_ASSIGN target must be a string');
  const target = raw.trim().replace(/^\$\./, '');
  const root = target.startsWith('conversation.') ? 'conversation.' : 'var.';
  const path = target.startsWith(root) ? target.slice(root.length) : target;
  for (const part of path.split('.')) {
    if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(part) || part.startsWith('__') || RESERVED.has(part)) {
      throw new Error('Invalid VARIABLE_ASSIGN target: ' + target);
    }
  }
  return root + path;
}

/** Validate both SDK-authored nodes and raw JSON before executing any step. */
export function validateVariableAssign(config: unknown): void {
  if (!isObject(config)) throw new Error('VARIABLE_ASSIGN requires a config object');
  const { assignments = {}, operations = [] } = config;
  if (!isObject(assignments) || !Array.isArray(operations)) {
    throw new Error('VARIABLE_ASSIGN requires an assignments object or operations array');
  }
  const keys = Object.keys(assignments);
  if (Boolean(keys.length) === Boolean(operations.length)) {
    throw new Error('VARIABLE_ASSIGN requires exactly one non-empty assignments or operations');
  }
  if (new Set(keys.map(variableTarget)).size !== keys.length) {
    throw new Error('Repeated VARIABLE_ASSIGN target requires operations');
  }
  for (const step of operations) {
    if (!isObject(step)) throw new Error('Invalid VARIABLE_ASSIGN operation');
    variableTarget(step.target);
    const { operator = 'set' } = step;
    if (typeof operator !== 'string' || !OPERATORS.has(operator.trim().toLowerCase())) {
      throw new Error('Invalid VARIABLE_ASSIGN operator: ' + operator);
    }
  }
}
