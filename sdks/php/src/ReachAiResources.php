<?php

declare(strict_types=1);

namespace ReachAI;

/**
 * Project-signed ReachAI resource client for PHP:
 * model generation/chat/embedding/rerank, knowledge retrieval (Multi-Query RRF & Parent-Document context window),
 * Prompt Registry templates, and cross-session project entity storage (ReachStore).
 */
final class ReachAiResources
{
    private const ALIAS_PATTERN = '/^[a-z][a-z0-9_-]{0,63}$/';
    private const STORE_SEGMENT_PATTERN = '/^[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}$/';
    private const STORE_KEY_PATTERN = '/^[A-Za-z0-9_][A-Za-z0-9_.:@-]{0,127}$/';

    /** @var Options */
    private $options;
    /** @var Credentials|null */
    private $credentials;
    /** @var Transport */
    private $transport;
    /** @var RegistryClient|null */
    private $registry;

    public function __construct(
        Options $options,
        ?Credentials $credentials = null,
        ?Transport $transport = null,
        ?RegistryClient $registry = null
    ) {
        $options->validate();
        $this->options = $options;
        $this->credentials = $credentials;
        $this->transport = $transport ?? new CurlTransport();
        $this->registry = $registry;
    }

    public function listAvailableModels(?string $alias = null): array
    {
        return $this->invoke('model/capabilities', $alias === null ? [] : ['alias' => self::requireAlias($alias)]);
    }

    public function uploadModelFile(string $alias, string $bytes, string $mimeType): string
    {
        return $this->invoke('model/files', ['alias' => self::requireAlias($alias),
            'mimeType' => $mimeType, 'data' => base64_encode($bytes)])['fileRef'];
    }

    public function ocr(string $alias, string $fileRef): array
    {
        return $this->invoke('model/media', ['alias' => self::requireAlias($alias), 'operation' => 'OCR', 'fileRef' => $fileRef]);
    }

    public function transcribe(string $alias, string $fileRef): array
    {
        return $this->invoke('model/media', ['alias' => self::requireAlias($alias), 'operation' => 'ASR', 'fileRef' => $fileRef]);
    }

    public function synthesizeSpeech(string $alias, string $text, ?string $voice = null): string
    {
        $audio = $this->invoke('model/media', ['alias' => self::requireAlias($alias), 'operation' => 'TTS', 'text' => $text, 'voice' => $voice]);
        $decoded = base64_decode($audio['data'], true);
        if ($decoded === false) throw new ReachAIException('Invalid speech response');
        return $decoded;
    }

    public function generate(string $modelAlias, string $prompt): string
    {
        $alias = self::requireAlias($modelAlias);
        if (trim($prompt) === '') {
            throw new \InvalidArgumentException('prompt is required');
        }
        $data = $this->invoke('model/generate', [
            'alias' => $alias,
            'prompt' => $prompt,
            'format' => 'text',
        ]);
        if (!is_string($data)) {
            throw new ReachAIException('expected text generation string');
        }
        return $data;
    }

    /** @return array<string, mixed> */
    public function generateJson(string $modelAlias, string $prompt): array
    {
        $alias = self::requireAlias($modelAlias);
        if (trim($prompt) === '') {
            throw new \InvalidArgumentException('prompt is required');
        }
        $data = $this->invoke('model/generate', [
            'alias' => $alias,
            'prompt' => $prompt,
            'format' => 'json',
        ]);
        if (!is_array($data) || ($data !== [] && Protocol::isList($data))) {
            throw new ReachAIException('expected JSON object generation output');
        }
        return $data;
    }

    /**
     * @param array<int, array<string, mixed>> $messages
     * @param array<string, mixed> $options temperature, topP, maxTokens, seed, stop, tools, toolChoice,
     *        responseFormat, jsonSchema, strictJsonSchema, schemaRepairRetries, fallbackAliases
     * @return array<string, mixed>
     */
    public function chat(string $modelAlias, array $messages, array $options = []): array
    {
        $alias = self::requireAlias($modelAlias);
        if ($messages === []) {
            throw new \InvalidArgumentException('messages must not be empty');
        }
        $body = [
            'alias' => $alias,
            'messages' => array_values($messages),
        ];
        foreach ([
            'temperature',
            'topP',
            'maxTokens',
            'seed',
            'stop',
            'tools',
            'toolChoice',
            'responseFormat',
            'jsonSchema',
            'strictJsonSchema',
            'schemaRepairRetries',
        ] as $field) {
            if (array_key_exists($field, $options) && $options[$field] !== null) {
                $body[$field] = $options[$field];
            }
        }
        if (!empty($options['fallbackAliases']) && is_array($options['fallbackAliases'])) {
            $fallbacks = [];
            foreach ($options['fallbackAliases'] as $candidate) {
                $fallbacks[] = self::requireAlias((string) $candidate);
            }
            $body['fallbackAliases'] = $fallbacks;
        }
        $data = $this->invoke('model/chat', $body);
        if (!is_array($data) || ($data !== [] && Protocol::isList($data))) {
            throw new ReachAIException('expected chat completion object');
        }
        return $data;
    }

    /**
     * @param array<int, string> $texts
     * @param array<int, string> $fallbackAliases
     * @return array<string, mixed>
     */
    public function embed(string $modelAlias, array $texts, array $fallbackAliases = []): array
    {
        $alias = self::requireAlias($modelAlias);
        if ($texts === []) {
            throw new \InvalidArgumentException('texts must not be empty');
        }
        $body = [
            'alias' => $alias,
            'texts' => array_values($texts),
        ];
        if ($fallbackAliases !== []) {
            $clean = [];
            foreach ($fallbackAliases as $candidate) {
                $clean[] = self::requireAlias((string) $candidate);
            }
            $body['fallbackAliases'] = $clean;
        }
        $data = $this->invoke('model/embed', $body);
        if (!is_array($data) || ($data !== [] && Protocol::isList($data))) {
            throw new ReachAIException('expected embedding response object');
        }
        return $data;
    }

    /**
     * @param array<int, string> $documents
     * @param array<int, string> $fallbackAliases
     * @return array<int, array<string, mixed>>
     */
    public function rerank(
        string $modelAlias,
        string $query,
        array $documents,
        ?int $topN = null,
        array $fallbackAliases = []
    ): array {
        $alias = self::requireAlias($modelAlias);
        if (trim($query) === '' || $documents === []) {
            throw new \InvalidArgumentException('query and documents are required');
        }
        $body = [
            'alias' => $alias,
            'query' => $query,
            'documents' => array_values($documents),
        ];
        if ($topN !== null && $topN > 0) {
            $body['topN'] = $topN;
        }
        if ($fallbackAliases !== []) {
            $clean = [];
            foreach ($fallbackAliases as $candidate) {
                $clean[] = self::requireAlias((string) $candidate);
            }
            $body['fallbackAliases'] = $clean;
        }
        $data = $this->invoke('model/rerank', $body);
        if (!is_array($data) || !isset($data['results']) || !is_array($data['results'])) {
            throw new ReachAIException('expected rerank response object');
        }
        return self::asObjectList($data['results']);
    }

    /**
     * @param array<int, string>|null $queries
     * @return array<int, array<string, mixed>>
     */
    public function searchKnowledge(
        string $knowledgeAlias,
        string $query,
        int $topK = 5,
        ?array $queries = null,
        ?int $contextWindowChunks = null
    ): array {
        $alias = self::requireAlias($knowledgeAlias);
        $body = [
            'alias' => $alias,
            'query' => $query,
            'topK' => $topK > 0 ? $topK : 5,
        ];
        if ($queries !== null && $queries !== []) {
            $body['queries'] = array_values($queries);
        }
        if ($contextWindowChunks !== null) {
            $body['contextWindowChunks'] = $contextWindowChunks;
        }
        $data = $this->invoke('knowledge/search', $body);
        return self::asObjectList($data);
    }

    /** @return array<string, mixed> */
    public function getPrompt(string $promptKey, ?int $version = null, ?string $label = null): array
    {
        if (trim($promptKey) === '') {
            throw new \InvalidArgumentException('promptKey is required');
        }
        $body = ['promptKey' => trim($promptKey)];
        if ($version !== null && $version > 0) {
            $body['version'] = $version;
        }
        if ($label !== null && trim($label) !== '') {
            $body['label'] = trim($label);
        }
        $data = $this->invoke('prompts/get', $body);
        if (!is_array($data) || ($data !== [] && Protocol::isList($data))) {
            throw new ReachAIException('expected prompt template object');
        }
        return $data;
    }

    /**
     * @param array<string, mixed> $variables
     * @return array<string, mixed>
     */
    public function renderPrompt(
        string $promptKey,
        array $variables = [],
        ?int $version = null,
        ?string $label = null
    ): array {
        if (trim($promptKey) === '') {
            throw new \InvalidArgumentException('promptKey is required');
        }
        $body = [
            'promptKey' => trim($promptKey),
            'variables' => $variables === [] ? (object) [] : $variables,
        ];
        if ($version !== null && $version > 0) {
            $body['version'] = $version;
        }
        if ($label !== null && trim($label) !== '') {
            $body['label'] = trim($label);
        }
        $data = $this->invoke('prompts/render', $body);
        if (!is_array($data) || ($data !== [] && Protocol::isList($data))) {
            throw new ReachAIException('expected rendered prompt object');
        }
        return $data;
    }

    /**
     * @param array<int, string> $namespace
     * @param array<string, mixed> $value
     * @param array<string, mixed> $options indexText, embeddingAlias, ttlSeconds
     * @return array<string, mixed>
     */
    public function storePut(array $namespace, string $key, array $value, array $options = []): array
    {
        $ns = self::normalizeStoreNamespace($namespace, false);
        $cleanKey = self::requireStoreKey($key);
        $body = [
            'namespace' => $ns,
            'key' => $cleanKey,
            'value' => $value === [] ? (object) [] : $value,
        ];
        if (array_key_exists('indexText', $options) && $options['indexText'] !== null) {
            $body['indexText'] = (string) $options['indexText'];
        }
        if (isset($options['embeddingAlias']) && trim((string) $options['embeddingAlias']) !== '') {
            $body['embeddingAlias'] = self::requireAlias((string) $options['embeddingAlias']);
        }
        if (isset($options['ttlSeconds']) && $options['ttlSeconds'] !== null) {
            $body['ttlSeconds'] = (int) $options['ttlSeconds'];
        }
        $data = $this->invoke('store/put', $body);
        if (!is_array($data) || ($data !== [] && Protocol::isList($data))) {
            throw new ReachAIException('expected store item object');
        }
        return $data;
    }

    /**
     * @param array<int, string> $namespace
     * @return array<string, mixed>|null
     */
    public function storeGet(array $namespace, string $key): ?array
    {
        $ns = self::normalizeStoreNamespace($namespace, false);
        $cleanKey = self::requireStoreKey($key);
        $data = $this->invoke('store/get', [
            'namespace' => $ns,
            'key' => $cleanKey,
        ]);
        if (!is_array($data)) {
            throw new ReachAIException('expected store get response');
        }
        if (($data['found'] ?? false) !== true || !isset($data['item']) || !is_array($data['item'])) {
            return null;
        }
        return $data['item'];
    }

    /**
     * @param array<int, string> $namespace
     */
    public function storeDelete(array $namespace, string $key): bool
    {
        $ns = self::normalizeStoreNamespace($namespace, false);
        $cleanKey = self::requireStoreKey($key);
        $data = $this->invoke('store/delete', [
            'namespace' => $ns,
            'key' => $cleanKey,
        ]);
        return is_array($data) && ($data['deleted'] ?? false) === true;
    }

    /**
     * @param array<string, mixed> $options namespacePrefix, query, filter, embeddingAlias, limit
     * @return array<int, array<string, mixed>>
     */
    public function storeSearch(array $options = []): array
    {
        $body = [];
        if (isset($options['namespacePrefix']) && is_array($options['namespacePrefix'])) {
            $prefix = self::normalizeStoreNamespace($options['namespacePrefix'], true);
            if ($prefix !== []) {
                $body['namespacePrefix'] = $prefix;
            }
        }
        if (isset($options['query']) && trim((string) $options['query']) !== '') {
            $body['query'] = trim((string) $options['query']);
        }
        if (isset($options['filter']) && is_array($options['filter']) && $options['filter'] !== []) {
            $body['filter'] = $options['filter'];
        }
        if (isset($options['embeddingAlias']) && trim((string) $options['embeddingAlias']) !== '') {
            $body['embeddingAlias'] = self::requireAlias((string) $options['embeddingAlias']);
        }
        if (isset($options['limit']) && (int) $options['limit'] > 0) {
            $body['limit'] = (int) $options['limit'];
        }
        $data = $this->invoke('store/search', $body);
        return self::asObjectList($data);
    }

    /**
     * @param array<int, string> $prefix
     * @return array<int, array<string, mixed>>
     */
    public function storeNamespaces(array $prefix = [], ?int $maxDepth = null, ?int $limit = null): array
    {
        $nsPrefix = self::normalizeStoreNamespace($prefix, true);
        $body = [];
        if ($nsPrefix !== []) {
            $body['prefix'] = $nsPrefix;
        }
        if ($maxDepth !== null && $maxDepth > 0) {
            $body['maxDepth'] = $maxDepth;
        }
        if ($limit !== null && $limit > 0) {
            $body['limit'] = $limit;
        }
        $data = $this->invoke('store/namespaces', $body);
        return self::asObjectList($data);
    }

    /**
     * @param array<string, mixed> $payload
     * @return mixed
     */
    private function invoke(string $operation, array $payload)
    {
        $credentials = $this->resolveCredentials();
        $path = '/api/project-resources/' . rawurlencode($this->options->projectCode) . '/' . $operation;
        $raw = Protocol::encodeJson($payload === [] ? (object) [] : $payload);
        $timestamp = (string) Protocol::nowMillis();
        $nonce = Protocol::uuid4();
        $headers = [
            'Content-Type' => 'application/json',
            'Accept' => 'application/json',
            'X-ReachAI-App-Key' => $credentials->appKey(),
            'X-ReachAI-Timestamp' => $timestamp,
            'X-ReachAI-Nonce' => $nonce,
            'X-ReachAI-Body-SHA256' => hash('sha256', $raw),
            'X-ReachAI-Signature' => Protocol::bodySignature(
                'POST',
                $path,
                $this->options->projectCode,
                $credentials->appKey(),
                $timestamp,
                $nonce,
                $raw,
                $credentials->appSecret()
            ),
        ];
        [$status, $responseBody] = $this->transport->post(
            rtrim($this->options->registryUrl, '/') . $path,
            $headers,
            $raw,
            $this->options->timeoutSeconds
        );
        if ($status < 200 || $status >= 300) {
            throw new HttpStatusException($status);
        }
        $envelope = json_decode($responseBody === '' ? '{}' : $responseBody, true, 512, JSON_BIGINT_AS_STRING);
        if (!is_array($envelope) || ($envelope !== [] && Protocol::isList($envelope))) {
            throw new ReachAIException('invalid ReachAI response');
        }
        if (!array_key_exists('code', $envelope) || (string) $envelope['code'] !== '200') {
            throw new ReachAIException('ReachAI application request rejected');
        }
        if (!array_key_exists('data', $envelope)) {
            throw new ReachAIException('missing ReachAI response data');
        }
        return $envelope['data'];
    }

    private function resolveCredentials(): Credentials
    {
        if ($this->credentials !== null) {
            return $this->credentials;
        }
        if ($this->registry !== null) {
            $loaded = $this->registry->credentials();
            if ($loaded !== null) {
                return $loaded;
            }
        }
        if ($this->options->appKey !== '' && $this->options->appSecret !== '') {
            $this->credentials = new Credentials($this->options->appKey, $this->options->appSecret);
            return $this->credentials;
        }
        throw new ReachAIException('project credentials unavailable; run the register command first');
    }

    private static function requireAlias(string $alias): string
    {
        $trimmed = trim($alias);
        if (preg_match(self::ALIAS_PATTERN, $trimmed) !== 1) {
            throw new \InvalidArgumentException('invalid ReachAI resource alias: ' . $alias);
        }
        return $trimmed;
    }

    /**
     * @param array<int, string> $namespace
     * @return array<int, string>
     */
    private static function normalizeStoreNamespace(array $namespace, bool $allowEmpty): array
    {
        if ($namespace === []) {
            if ($allowEmpty) {
                return [];
            }
            throw new \InvalidArgumentException('store namespace is required');
        }
        if (count($namespace) > 6) {
            throw new \InvalidArgumentException('store namespace depth cannot exceed 6');
        }
        $normalized = [];
        foreach ($namespace as $part) {
            $seg = trim((string) $part);
            if (preg_match(self::STORE_SEGMENT_PATTERN, $seg) !== 1 || strpos($seg, '..') !== false) {
                throw new \InvalidArgumentException('invalid store namespace segment: ' . $part);
            }
            $normalized[] = $seg;
        }
        return $normalized;
    }

    private static function requireStoreKey(string $key): string
    {
        $trimmed = trim($key);
        if (preg_match(self::STORE_KEY_PATTERN, $trimmed) !== 1) {
            throw new \InvalidArgumentException('invalid store key: ' . $key);
        }
        return $trimmed;
    }

    /**
     * @param mixed $data
     * @return array<int, array<string, mixed>>
     */
    private static function asObjectList($data): array
    {
        if (!is_array($data) || ($data !== [] && !Protocol::isList($data))) {
            throw new ReachAIException('expected JSON array response');
        }
        $out = [];
        foreach ($data as $item) {
            if (is_array($item)) {
                $out[] = $item;
            }
        }
        return $out;
    }
}
