<?php

declare(strict_types=1);

namespace ReachAI;

use InvalidArgumentException;

/** Signed project index. Only the host can authorize a candidate for display. */
final class BusinessIndex
{
    private RegistryClient $client;
    private string $code;
    private string $path;

    public function __construct(RegistryClient $client, string $project, string $code)
    {
        if (!preg_match('/^[a-z0-9][a-z0-9_-]{0,95}$/D', $project) || !preg_match('/^[A-Za-z][A-Za-z0-9_]{1,62}$/D', $code)) {
            throw new InvalidArgumentException('Invalid business index path');
        }
        $this->client = $client;
        $this->code = $code;
        $this->path = "/api/knowledge-ingress/projects/$project/biz-index/$code/";
    }

    private function send(string $operation, array $body): array
    {
        $response = $this->client->post($this->path . $operation, $body, false, true, true);
        if (($response['code'] ?? null) !== 200 || !is_array($response['data'] ?? null)) {
            throw new ReachAIException('Invalid business index response');
        }
        return $response['data'];
    }

    private static function text($value): bool
    {
        return is_string($value) && trim($value) !== '';
    }

    public function declare(array $definition): array
    {
        if (is_array($definition['fieldSchema'] ?? null)) {
            $definition['fieldSchema'] = json_encode($definition['fieldSchema'], JSON_THROW_ON_ERROR | JSON_UNESCAPED_UNICODE);
        }
        $data = $this->send('declare', $definition);
        if (($data['indexCode'] ?? null) !== $this->code || !in_array($data['status'] ?? null, ['PENDING', 'ACTIVE', 'CONFLICT'], true)) {
            throw new ReachAIException('Invalid declaration response');
        }
        return $data;
    }

    private function write(string $operation, array $records): array
    {
        if (!$records || count($records) > 500 || !Protocol::isList($records)) {
            throw new InvalidArgumentException('Expected a list of 1..500 records');
        }
        foreach ($records as $record) {
            if (!self::text($record['bizId'] ?? null) || !is_int($record['revision'] ?? null) || $record['revision'] < 1 ||
                ($operation !== 'delete' && (!is_array($record['fields'] ?? null) || Protocol::isList($record['fields'])))) {
                throw new InvalidArgumentException('Expected bizId, positive integer revision and upsert fields');
            }
        }
        $data = $this->send($operation, $operation === 'batch' ? ['items' => $records] : $records[0]);
        $items = $data['items'] ?? null;
        if (!is_array($items) || !Protocol::isList($items) || count($items) !== count($records)) {
            throw new IndexWriteException($data);
        }
        $accepted = 0;
        foreach ($items as $i => $row) {
            if (($row['bizId'] ?? null) !== $records[$i]['bizId'] || ($row['revision'] ?? null) !== $records[$i]['revision']
                || !in_array($row['status'] ?? null, ['ACCEPTED', 'UNCHANGED'], true)) {
                throw new IndexWriteException($data);
            }
            if ($row['status'] === 'ACCEPTED') {
                ++$accepted;
            }
        }
        if (($data['received'] ?? null) !== count($items) || ($data['accepted'] ?? null) !== $accepted
            || ($data['unchanged'] ?? null) !== count($items) - $accepted || ($data['failed'] ?? null) !== 0) {
            throw new IndexWriteException($data);
        }
        return $data;
    }

    public function upsert(array $record): array
    {
        return $this->write('upsert', [$record]);
    }

    public function batchUpsert(array $items): array
    {
        return $this->write('batch', $items);
    }

    public function delete(string $bizId, int $revision): array
    {
        return $this->write('delete', [['bizId' => $bizId, 'revision' => $revision]]);
    }

    public function deliver(array $event): array
    {
        $record = $event['record'] ?? [];
        if (($event['operation'] ?? null) === 'UPSERT') {
            return $this->upsert($record);
        }
        if (($event['operation'] ?? null) === 'DELETE') {
            return $this->delete($record['bizId'] ?? '', $record['revision'] ?? 0);
        }
        throw new InvalidArgumentException('Expected UPSERT or DELETE');
    }

    public function initialize(?string $cursor, callable $loadPage, callable $checkpoint): int
    {
        $seen = [$cursor => true];
        $count = 0;
        while (true) {
            $page = $loadPage($cursor);
            $items = $page['items'] ?? null;
            if (!is_array($items)) {
                throw new InvalidArgumentException('Expected an items array');
            }
            if (!$items) {
                return $count;
            }
            $cursor = $page['nextCursor'] ?? null;
            if (!self::text($cursor) || isset($seen[$cursor])) {
                throw new InvalidArgumentException('Page cursor did not advance');
            }
            $this->batchUpsert($items);
            $checkpoint($cursor);
            $seen[$cursor] = true;
            $count += count($items);
        }
    }

    public function status(string ...$bizIds): array
    {
        if (!$bizIds || count($bizIds) > 100 || count(array_filter($bizIds, [self::class, 'text'])) !== count($bizIds)) {
            throw new InvalidArgumentException('Expected 1..100 IDs');
        }
        $items = $this->send('status', ['bizIds' => $bizIds])['items'] ?? null;
        if (!is_array($items) || !Protocol::isList($items) || count($items) !== count($bizIds)) {
            throw new ReachAIException('Incomplete index status');
        }
        foreach ($items as $i => $row) {
            if (($row['bizId'] ?? null) !== $bizIds[$i] || !in_array($row['status'] ?? null,
                ['PENDING', 'READY', 'DELETED', 'FAILED', 'MISSING'], true)
                || ($row['status'] !== 'MISSING' && (!is_int($row['revision'] ?? null) || $row['revision'] < 1))) {
                throw new ReachAIException('Invalid index status');
            }
        }
        return $items;
    }

    public function search(array $query): array
    {
        $query['topK'] = $query['topK'] ?? 10;
        if (!is_int($query['topK']) || $query['topK'] < 1 || $query['topK'] > 50 ||
            self::text($query['query'] ?? null) === self::text($query['similarBizId'] ?? null)) {
            throw new InvalidArgumentException('Expected query or similarBizId and topK in 1..50');
        }
        $data = $this->send('search', $query);
        $hits = $data['results'] ?? null;
        if (!is_int($data['costMs'] ?? null) || $data['costMs'] < 0 || !is_array($hits) ||
            !Protocol::isList($hits) || count($hits) > $query['topK']) {
            throw new ReachAIException('Invalid search response');
        }
        $result = [];
        foreach ($hits as $row) {
            if (!self::text($row['bizId'] ?? null) || !self::text($row['sourceVersion'] ?? null)
                || !(is_int($row['score'] ?? null) || is_float($row['score'] ?? null)) || !is_finite($row['score'])) {
                throw new ReachAIException('Invalid index candidate');
            }
            $result[] = array_intersect_key($row, ['bizId' => true, 'score' => true, 'sourceVersion' => true]);
        }
        return $result;
    }

    public function similar(string $similarBizId, int $topK = 10): array
    {
        return $this->search(compact('similarBizId', 'topK'));
    }

    public function searchVisible(array $query, callable $loadVisible): array
    {
        $target = $query['topK'] ?? 10;
        $seen = $result = [];
        for ($round = 0, $limit = $target; $round < 3; ++$round, $limit = min(50, 2 * $limit)) {
            $query['topK'] = $limit;
            $hits = $this->search($query);
            $ids = [];
            foreach ($hits as $hit) {
                $id = $hit['bizId'];
                if (!isset($seen[$id])) {
                    $seen[$id] = true;
                    $ids[] = $id;
                }
            }
            if ($ids) {
                $batch = $loadVisible(array_values($ids));
                if (!is_array($batch)) {
                    throw new InvalidArgumentException('Expected an ID to authorized row mapping');
                }
                foreach ($ids as $id) {
                    if (isset($batch[$id])) {
                        $result[] = $batch[$id];
                    }
                    if (count($result) === $target) {
                        return $result;
                    }
                }
            }
            if (count($hits) < $limit || $limit === 50) {
                break;
            }
        }
        return $result;
    }
}
