const retired: Record<string, string[]> = {
  TEMPLATE: ['content'],
  VARIABLE_AGGREGATOR: ['mode'],
  IF_ELSE: ['groups', 'cases', 'conditions'],
  PARAMETER_EXTRACT: ['parameters', 'mode', 'input'],
  INTENT_CLASSIFIER: ['categories', 'input'],
  DOCUMENT_EXTRACT: ['source'],
  KNOWLEDGE_RETRIEVAL: ['knowledgeBaseCode', 'minScore'],
  KNOWLEDGE_WRITE: ['title', 'content', 'writeMode', 'mode', 'tags'],
  HUMAN_APPROVAL: ['assigneeMode', 'approvers', 'approverUserIds', 'approverRoleCodes', 'timeoutAction'],
};

export function invalidNodeField(type: string, cfg: Record<string, unknown>): string | undefined {
  const alias = retired[type]?.find(key => Object.hasOwn(cfg, key));
  if (alias) return alias;
  if (type === 'PARAMETER_EXTRACT' && cfg.extractMode !== 'expression' && cfg.extractMode !== 'llm') return 'extractMode';
  if (type === 'DOCUMENT_EXTRACT' && (typeof cfg.sourceExpression !== 'string' || !cfg.sourceExpression.trim())) return 'sourceExpression';
  if (type === 'CODE' && Object.hasOwn(cfg, 'language') && (typeof cfg.language !== 'string'
      || !['javascript', 'python', 'expression'].includes(cfg.language.trim().toLowerCase()))) return 'language';
  if (type === 'KNOWLEDGE_RETRIEVAL') {
    const codes = cfg.knowledgeBaseCodes;
    if (!Array.isArray(codes) || !codes.length || codes.some(code => typeof code !== 'string' || !code.trim())) return 'knowledgeBaseCodes';
    const threshold = cfg.similarityThreshold;
    if (threshold != null && (typeof threshold !== 'number' || !Number.isFinite(threshold) || threshold < 0 || threshold > 1)) {
      return 'similarityThreshold';
    }
  }
}

export function validateNodeFields(type: string, cfg: Record<string, unknown>, options?: object): void {
  const invalid = invalidNodeField(type, cfg)
    ?? (options && retired[type]?.find(key => Object.hasOwn(options, key)));
  if (invalid) {
    const hint = type === 'KNOWLEDGE_RETRIEVAL' ? ' Use knowledgeBaseCodes and similarityThreshold.' : '';
    throw new TypeError(type + ' invalid config.' + invalid + '.' + hint);
  }
}
