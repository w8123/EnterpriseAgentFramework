<?php

declare(strict_types=1);

namespace ReachAI;

/**
 * Extended HTTP client supporting signed GET and POST project requests
 * (used by ReachWorkflowClient while keeping Transport backward-compatible).
 */
interface HttpTransport extends Transport
{
    /**
     * Send a GET and return [statusCode, responseBody]. Must not follow redirects.
     *
     * @param array<string, string> $headers
     * @return array{0: int, 1: string}
     */
    public function get(string $url, array $headers, int $timeoutSeconds): array;
}
