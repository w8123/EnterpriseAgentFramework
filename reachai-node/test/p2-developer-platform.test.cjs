'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { ReachAiClient } = require('../dist/index.js');

test('ReachAiClient supports P2 ReachStore entity store and advanced knowledge search options', async () => {
  const seen = [];
  const mockFetch = async (url, init) => {
    const body = JSON.parse(Buffer.from(init.body).toString('utf8'));
    seen.push({ url: String(url), body });
    const jsonResp = (data) => ({
      ok: true,
      status: 200,
      async json() {
        return { code: 200, data };
      },
    });
    if (String(url).endsWith('/store/put')) {
      return jsonResp({
        projectCode: 'crm-service',
        namespace: ['customer', 'cust_1024'],
        namespacePath: 'customer/cust_1024',
        key: 'prefs',
        value: { tier: 'VIP' },
        contentDigest: 'd1',
      });
    }
    if (String(url).endsWith('/store/get')) {
      if (body.key === 'missing') return jsonResp({ found: false, item: null });
      return jsonResp({
        found: true,
        item: {
          projectCode: 'crm-service',
          namespace: ['customer', 'cust_1024'],
          namespacePath: 'customer/cust_1024',
          key: 'prefs',
          value: { tier: 'VIP' },
        },
      });
    }
    if (String(url).endsWith('/store/search')) {
      return jsonResp([
        {
          namespace: ['customer', 'cust_1024'],
          namespacePath: 'customer/cust_1024',
          key: 'prefs',
          value: { tier: 'VIP' },
          score: 0.93,
          matchType: 'HYBRID',
        },
      ]);
    }
    if (String(url).endsWith('/store/namespaces')) {
      return jsonResp([{ namespace: ['customer'], namespacePath: 'customer', itemCount: 4 }]);
    }
    if (String(url).endsWith('/store/delete')) {
      return jsonResp({ deleted: true });
    }
    if (String(url).endsWith('/knowledge/search')) {
      return jsonResp([
        {
          chunkId: 'c1',
          fileId: 'f1',
          title: 'Policy',
          score: 0.9,
          content: 'clause',
          sectionPath: '1.2',
          parentContext: 'expanded section',
        },
      ]);
    }
    throw new Error(`Unexpected URL: ${url}`);
  };

  const client = new ReachAiClient({
    registryUrl: 'https://reach.example.com',
    projectCode: 'crm-service',
    appKey: 'ak',
    appSecret: 'sk',
    fetch: mockFetch,
  });

  const saved = await client.storePut(['customer', 'cust_1024'], 'prefs', { tier: 'VIP' }, {
    embeddingAlias: 'default_embed',
    ttlSeconds: 3600,
  });
  assert.equal(saved.namespacePath, 'customer/cust_1024');
  assert.equal(saved.value.tier, 'VIP');

  const got = await client.storeGet('customer/cust_1024', 'prefs');
  assert.equal(got.key, 'prefs');
  assert.equal(await client.storeGet('customer/cust_1024', 'missing'), null);

  const hits = await client.storeSearch({
    namespacePrefix: ['customer'],
    query: 'VIP',
    filter: { tier: 'VIP' },
    embeddingAlias: 'default_embed',
    limit: 5,
  });
  assert.equal(hits.length, 1);
  assert.equal(hits[0].matchType, 'HYBRID');

  const ns = await client.storeNamespaces({ prefix: 'customer', maxDepth: 1, limit: 10 });
  assert.equal(ns[0].itemCount, 4);
  assert.equal(await client.storeDelete(['customer', 'cust_1024'], 'prefs'), true);

  const ev = await client.searchKnowledge('kb_policy', 'refund', 4, {
    queries: ['cold chain refund'],
    contextWindowChunks: 1,
  });
  assert.equal(ev[0].parentContext, 'expanded section');
  assert.equal(seen[seen.length - 1].body.contextWindowChunks, 1);

  await assert.rejects(() => client.storeGet('customer/../bad', 'prefs'));
});
