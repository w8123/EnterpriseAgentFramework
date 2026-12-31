type Data = Record<string, unknown>;
type MaybeAsync<T> = T | Promise<T>;
type Key = {bizId: string; revision: number};
export type IndexRecord = Key & {fields: Data; sourceVersion?: string; bizType?: string; ownerUserId?: string; ownerOrgId?: string};
export type IndexEvent = {operation:'UPSERT'; record:IndexRecord} | {operation:'DELETE'; record:Key};
export type IndexQuery = {query?:string; similarBizId?:string; topK?:number; mode?:'HYBRID'|'EXACT'|'KEYWORD'|'VECTOR';
  conditions?:{field:string; op:'EQ'|'IN'|'GTE'|'LTE'|'GT'|'LT'; value:unknown}[]; scoreThreshold?:number};
export type IndexCandidate = {bizId:string; score:number; sourceVersion:string};
export type IndexPage = {items:IndexRecord[]; nextCursor?:string};
export type IndexDefinition = {indexName:string; sourceSystem:string; textTemplate?:string;
  fieldSchema:string | {fields:{name:string; type:string; label?:string; semantic?:boolean; keyword?:boolean;
    filterable?:boolean; required?:boolean; weight?:number}[]}};

function object(value: unknown): value is Data {
  return !!value && typeof value === 'object' && !Array.isArray(value);
}
function text(value:unknown): value is string { return typeof value === 'string' && value.trim().length > 0; }

export class IndexWriteError extends Error {
  constructor(readonly receipt: Data) { super('Business index write rejected or incomplete'); }
}

/** Project-signed candidate search. Authorization is exclusively the host's responsibility. */
export class BusinessIndex {
  private readonly path: string;
  constructor(project:string, private readonly code:string, private readonly post:(path:string, body:unknown)=>Promise<Data>) {
    if (!/^[a-z0-9][a-z0-9_-]{0,95}$/.test(project) || !/^[A-Za-z][A-Za-z0-9_]{1,62}$/.test(code))
      throw new Error('Invalid business index');
    this.path = '/api/knowledge-ingress/projects/' + project + '/biz-index/' + code + '/';
  }

  private async send(operation:string, body:unknown): Promise<Data> {
    const envelope = await this.post(this.path + operation, body);
    if (envelope?.code !== 200 || !object(envelope.data)) throw new Error('Invalid business index response');
    return envelope.data;
  }

  async declare(definition:IndexDefinition) {
    const schema = definition.fieldSchema;
    const reply = await this.send('declare', {...definition, fieldSchema: typeof schema === 'string' ? schema : JSON.stringify(schema)});
    if (reply.indexCode !== this.code || !['PENDING','ACTIVE','CONFLICT'].some(s => s === reply.status))
      throw new Error('Invalid index declaration response');
    return reply;
  }

  private async write(op:string, records:Key[]) {
    if (!records.length || records.length > 500) throw new Error('Expected 1..500 records');
    const expected = records.map(record => {
      const {bizId, revision} = record;
      if (!text(bizId) || !Number.isSafeInteger(revision) || revision < 1 ||
          (op !== 'delete' && !object((record as IndexRecord).fields))) throw new Error('Invalid index record');
      return {bizId, revision};
    });
    const data = await this.send(op, op === 'batch' ? {items:records} : records[0]);
    if (!Array.isArray(data.items) || data.items.length !== expected.length) throw new IndexWriteError(data);
    let accepted = 0;
    for (const [i, row] of data.items.entries()) {
      if (row?.bizId !== expected[i].bizId || row.revision !== expected[i].revision) throw new IndexWriteError(data);
      if (row.status === 'ACCEPTED') accepted++;
      else if (row.status !== 'UNCHANGED') throw new IndexWriteError(data);
    }
    if (data.received !== expected.length || data.accepted !== accepted ||
        data.unchanged !== expected.length - accepted || data.failed !== 0) throw new IndexWriteError(data);
    return data;
  }

  upsert(record:IndexRecord) { return this.write('upsert', [record]); }
  batchUpsert(items:IndexRecord[]) { return this.write('batch', items); }
  delete(bizId:string, revision:number) { return this.write('delete', [{bizId, revision}]); }

  async deliver(event:IndexEvent) {
    if (event.operation === 'UPSERT') return this.upsert(event.record);
    if (event.operation === 'DELETE') return this.delete(event.record.bizId, event.record.revision);
    throw new Error('Expected UPSERT or DELETE');
  }

  async initialize(cursor:string|null, loadPage:(cursor:string|null)=>MaybeAsync<IndexPage>,
                   checkpoint:(cursor:string)=>MaybeAsync<void>): Promise<number> {
    const seen = new Set([cursor]);
    let count = 0;
    for (;;) {
      const {items,nextCursor} = await loadPage(cursor);
      if (!Array.isArray(items)) throw new Error('Expected an items array');
      if (!items.length) return count;
      if (!text(nextCursor) || seen.has(nextCursor)) throw new Error('Page cursor did not advance');
      await this.batchUpsert(items);
      await checkpoint(nextCursor);
      seen.add(nextCursor);
      cursor = nextCursor;
      count += items.length;
    }
  }

  async status(...bizIds:string[]):Promise<Data[]> {
    if (!bizIds.length || bizIds.length > 100 || !bizIds.every(text)) throw new Error('Expected 1..100 IDs');
    const {items} = await this.send('status', {bizIds});
    if (!Array.isArray(items) || items.length !== bizIds.length || items.some((row, i) =>
        row?.bizId !== bizIds[i] || !['PENDING','READY','FAILED','DELETED','MISSING'].includes(row.status)
        || (row.status !== 'MISSING' && (!Number.isSafeInteger(row.revision) || row.revision < 1))))
      throw new Error('Invalid index status');
    return items;
  }

  async search(query:IndexQuery):Promise<IndexCandidate[]> {
    const topK = query.topK ?? 10;
    if (text(query.query) === text(query.similarBizId) || !Number.isInteger(topK) || topK < 1 || topK > 50)
      throw new Error('Expected query or similarBizId and topK in 1..50');
    const {results,costMs} = await this.send('search', {...query, topK});
    if (!Number.isSafeInteger(costMs) || (costMs as number) < 0 || !Array.isArray(results) || results.length > topK)
      throw new Error('Invalid search response');
    return results.map(({bizId,score,sourceVersion}) => {
      if (!text(bizId) || !text(sourceVersion) || !Number.isFinite(score)) throw new Error('Invalid index candidate');
      return {bizId,score,sourceVersion};
    });
  }

  similar(similarBizId:string, topK = 10) { return this.search({similarBizId,topK}); }

  async searchVisible<T>(query:IndexQuery, loadVisible:(ids:string[])=>MaybeAsync<ReadonlyMap<string,T>>):Promise<T[]> {
    const target = query.topK ?? 10;
    const seen = new Set<string>();
    const rows:T[] = [];
    for (let round = 0, topK = target; round < 3; round++, topK = Math.min(topK * 2, 50)) {
      const hits = await this.search({...query, topK});
      const ids = [...new Set(hits.map(h => h.bizId).filter(id => !seen.has(id)))];
      if (ids.length) {
        const batch = await loadVisible([...ids]);
        for (const id of ids) {
          seen.add(id);
          const row = batch.get(id);
          if (row != null) rows.push(row);
          if (rows.length === target) return rows;
        }
      }
      if (hits.length < topK || topK === 50) break;
    }
    return rows;
  }
}
