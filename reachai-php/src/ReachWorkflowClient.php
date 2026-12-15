<?php

declare(strict_types=1);

namespace ReachAI;

/**
 * Project-signed Workflow execution client for PHP:
 * run/start published workflows, inspect trace and step checkpoints, update state (Time-Travel),
 * recover/signal/cancel executions, submit evaluation feedback, and append client spans.
 */
final class ReachWorkflowClient
{
    private const EXECUTION_ID_PATTERN = '/^[A-Za-z0-9_-]{4,96}$/';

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

    /**
     * @param array<string, mixed> $inputs
     * @param array<string, mixed> $options versionId, message, timeoutMs, actorId, idempotencyKey,
     *        businessKey, callbackUrl, callbackSecret, webhookFormat, conversationId, interruptBefore, interruptAfter
     * @return array<string, mixed>
     */
    public function run(string $workflowCode, array $inputs = [], array $options = []): array
    {
        return $this->requestObject('POST', '/run', self::buildRunPayload($workflowCode, $inputs, $options));
    }

    /**
     * @param array<string, mixed> $inputs
     * @param array<string, mixed> $options
     * @return array<string, mixed>
     */
    public function start(string $workflowCode, array $inputs = [], array $options = []): array
    {
        return $this->requestObject('POST', '/start', self::buildRunPayload($workflowCode, $inputs, $options));
    }

    /** @return array<string, mixed> */
    public function get(string $executionId): array
    {
        $id = self::requireExecutionId($executionId);
        return $this->requestObject('GET', '/executions/' . $id, null);
    }

    /** @return array<int, array<string, mixed>> */
    public function listByBusinessKey(string $businessKey, int $limit = 20): array
    {
        if (trim($businessKey) === '') {
            throw new \InvalidArgumentException('businessKey is required');
        }
        $effectiveLimit = $limit <= 0 ? 20 : ($limit > 100 ? 100 : $limit);
        $obj = $this->requestObject('POST', '/executions/query', [
            'businessKey' => trim($businessKey),
            'limit' => $effectiveLimit,
        ]);
        if (isset($obj['items']) && is_array($obj['items'])) {
            return self::asObjectList($obj['items']);
        }
        return [];
    }

    /** @return array<string, mixed> */
    public function getTrace(string $executionId): array
    {
        $id = self::requireExecutionId($executionId);
        return $this->requestObject('GET', '/executions/' . $id . '/trace', null);
    }

    /** @return array<int, array<string, mixed>> */
    public function listCheckpoints(string $executionId): array
    {
        $id = self::requireExecutionId($executionId);
        $data = $this->requestAny('GET', '/executions/' . $id . '/checkpoints', null);
        if (is_array($data) && isset($data['items']) && is_array($data['items'])) {
            return self::asObjectList($data['items']);
        }
        return self::asObjectList($data);
    }

    /** @return array<string, mixed> */
    public function getCheckpoint(string $executionId, string $checkpointId): array
    {
        $id = self::requireExecutionId($executionId);
        $cpId = self::requireExecutionId($checkpointId);
        return $this->requestObject('GET', '/executions/' . $id . '/checkpoints/' . $cpId, null);
    }

    /**
     * @param array<string, mixed> $options checkpointId, asNode, resumeNodeId, actorId, values,
     *        conversationVariables, nodeOutputs, forkAndRun, allowSideEffectReplay, interruptBefore, interruptAfter
     * @return array<string, mixed>
     */
    public function updateState(string $executionId, array $options = []): array
    {
        $id = self::requireExecutionId($executionId);
        $body = [
            'forkAndRun' => (bool) ($options['forkAndRun'] ?? false),
            'allowSideEffectReplay' => (bool) ($options['allowSideEffectReplay'] ?? false),
        ];
        foreach (['checkpointId', 'asNode', 'resumeNodeId', 'actorId'] as $strField) {
            if (isset($options[$strField]) && trim((string) $options[$strField]) !== '') {
                $body[$strField] = trim((string) $options[$strField]);
            }
        }
        foreach (['values', 'conversationVariables', 'nodeOutputs'] as $mapField) {
            if (isset($options[$mapField]) && is_array($options[$mapField])) {
                $body[$mapField] = $options[$mapField] === [] ? (object) [] : $options[$mapField];
            }
        }
        foreach (['interruptBefore', 'interruptAfter'] as $listField) {
            if (!empty($options[$listField]) && is_array($options[$listField])) {
                $body[$listField] = array_values($options[$listField]);
            }
        }
        return $this->requestObject('POST', '/executions/' . $id . '/state', $body);
    }

    /**
     * @param array<string, mixed> $options checkpointId, actorId, allowSideEffectReplay, interruptBefore, interruptAfter
     * @return array<string, mixed>
     */
    public function recover(string $executionId, array $options = []): array
    {
        $id = self::requireExecutionId($executionId);
        $body = [
            'allowSideEffectReplay' => (bool) ($options['allowSideEffectReplay'] ?? false),
        ];
        foreach (['checkpointId', 'actorId'] as $strField) {
            if (isset($options[$strField]) && trim((string) $options[$strField]) !== '') {
                $body[$strField] = trim((string) $options[$strField]);
            }
        }
        foreach (['interruptBefore', 'interruptAfter'] as $listField) {
            if (!empty($options[$listField]) && is_array($options[$listField])) {
                $body[$listField] = array_values($options[$listField]);
            }
        }
        return $this->requestObject('POST', '/executions/' . $id . '/recover', $body);
    }

    /**
     * @param array<string, mixed> $options action, values, message, idempotencyKey, actorId
     * @return array<string, mixed>
     */
    public function signal(string $executionId, array $options = []): array
    {
        $id = self::requireExecutionId($executionId);
        $action = isset($options['action']) && trim((string) $options['action']) !== ''
            ? trim((string) $options['action'])
            : 'submit';
        $body = ['action' => $action];
        if (isset($options['values']) && is_array($options['values'])) {
            $body['values'] = $options['values'] === [] ? (object) [] : $options['values'];
        }
        foreach (['message', 'idempotencyKey', 'actorId'] as $strField) {
            if (isset($options[$strField]) && trim((string) $options[$strField]) !== '') {
                $body[$strField] = trim((string) $options[$strField]);
            }
        }
        return $this->requestObject('POST', '/executions/' . $id . '/signal', $body);
    }

    /** @return array<string, mixed> */
    public function cancel(string $executionId): array
    {
        $id = self::requireExecutionId($executionId);
        return $this->requestObject('POST', '/executions/' . $id . '/cancel', []);
    }

    /**
     * @param array<string, mixed> $feedback key (required), score, value, comment, source, actorId, correction
     * @return array<string, mixed>
     */
    public function submitFeedback(string $executionId, array $feedback): array
    {
        $id = self::requireExecutionId($executionId);
        $key = isset($feedback['key']) ? trim((string) $feedback['key']) : '';
        if ($key === '') {
            throw new \InvalidArgumentException('feedback key is required');
        }
        $body = ['key' => $key];
        if (array_key_exists('score', $feedback) && $feedback['score'] !== null) {
            $body['score'] = (float) $feedback['score'];
        }
        foreach (['value', 'comment', 'source', 'actorId'] as $strField) {
            if (isset($feedback[$strField]) && (string) $feedback[$strField] !== '') {
                $body[$strField] = (string) $feedback[$strField];
            }
        }
        if (isset($feedback['correction']) && is_array($feedback['correction'])) {
            $body['correction'] = $feedback['correction'] === [] ? (object) [] : $feedback['correction'];
        }
        return $this->requestObject('POST', '/executions/' . $id . '/feedback', $body);
    }

    /** @return array<int, array<string, mixed>> */
    public function listFeedback(string $executionId): array
    {
        $id = self::requireExecutionId($executionId);
        $data = $this->requestAny('GET', '/executions/' . $id . '/feedback', null);
        if (is_array($data) && isset($data['items']) && is_array($data['items'])) {
            return self::asObjectList($data['items']);
        }
        return self::asObjectList($data);
    }

    /**
     * @param array<int, array<string, mixed>> $spans
     * @return array<string, mixed>
     */
    public function appendClientSpans(string $executionId, array $spans): array
    {
        $id = self::requireExecutionId($executionId);
        if ($spans === [] || count($spans) > 64) {
            throw new \InvalidArgumentException('spans must contain 1..64 items');
        }
        return $this->requestObject('POST', '/executions/' . $id . '/spans', [
            'spans' => array_values($spans),
        ]);
    }

    /**
     * @param array<string, mixed> $inputs
     * @param array<string, mixed> $options
     * @return array<string, mixed>
     */
    private static function buildRunPayload(string $workflowCode, array $inputs, array $options): array
    {
        if (trim($workflowCode) === '') {
            throw new \InvalidArgumentException('workflowCode is required');
        }
        $body = [
            'workflowCode' => trim($workflowCode),
            'inputs' => $inputs === [] ? (object) [] : $inputs,
        ];
        foreach (['versionId', 'timeoutMs'] as $intField) {
            if (isset($options[$intField]) && $options[$intField] !== null) {
                $body[$intField] = (int) $options[$intField];
            }
        }
        foreach ([
            'message',
            'actorId',
            'idempotencyKey',
            'businessKey',
            'callbackUrl',
            'callbackSecret',
            'webhookFormat',
            'conversationId',
        ] as $strField) {
            if (isset($options[$strField]) && trim((string) $options[$strField]) !== '') {
                $body[$strField] = trim((string) $options[$strField]);
            }
        }
        foreach (['interruptBefore', 'interruptAfter'] as $listField) {
            if (!empty($options[$listField]) && is_array($options[$listField])) {
                $body[$listField] = array_values($options[$listField]);
            }
        }
        return $body;
    }

    /**
     * @param array<string, mixed>|null $payload
     * @return array<string, mixed>
     */
    private function requestObject(string $method, string $suffix, ?array $payload): array
    {
        $data = $this->requestAny($method, $suffix, $payload);
        if (!is_array($data) || ($data !== [] && Protocol::isList($data))) {
            throw new ReachAIException('expected JSON object response');
        }
        return $data;
    }

    /**
     * @param array<string, mixed>|null $payload
     * @return mixed
     */
    private function requestAny(string $method, string $suffix, ?array $payload)
    {
        $credentials = $this->resolveCredentials();
        $path = '/api/project-workflows/' . rawurlencode($this->options->projectCode) . $suffix;
        $raw = $method === 'GET'
            ? ''
            : Protocol::encodeJson(($payload === null || $payload === []) ? (object) [] : $payload);
        $timestamp = (string) Protocol::nowMillis();
        $nonce = Protocol::uuid4();
        $headers = [
            'Accept' => 'application/json',
            'X-ReachAI-App-Key' => $credentials->appKey(),
            'X-ReachAI-Timestamp' => $timestamp,
            'X-ReachAI-Nonce' => $nonce,
            'X-ReachAI-Body-SHA256' => hash('sha256', $raw),
            'X-ReachAI-Signature' => Protocol::bodySignature(
                $method,
                $path,
                $this->options->projectCode,
                $credentials->appKey(),
                $timestamp,
                $nonce,
                $raw,
                $credentials->appSecret()
            ),
        ];
        if ($method !== 'GET') {
            $headers['Content-Type'] = 'application/json';
        }
        $url = rtrim($this->options->registryUrl, '/') . $path;
        if ($method === 'GET') {
            if (!$this->transport instanceof HttpTransport) {
                throw new ReachAIException('transport must implement ReachAI\\HttpTransport for GET workflow requests');
            }
            [$status, $responseBody] = $this->transport->get($url, $headers, $this->options->timeoutSeconds);
        } else {
            [$status, $responseBody] = $this->transport->post($url, $headers, $raw, $this->options->timeoutSeconds);
        }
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

    private static function requireExecutionId(string $executionId): string
    {
        $trimmed = trim($executionId);
        if (preg_match(self::EXECUTION_ID_PATTERN, $trimmed) !== 1) {
            throw new \InvalidArgumentException('invalid ReachAI execution or checkpoint id: ' . $executionId);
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
