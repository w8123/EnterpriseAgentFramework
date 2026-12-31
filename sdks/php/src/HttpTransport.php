<?php

declare(strict_types=1);

namespace ReachAI;

/**
 * Workflow requests require both signed GET and POST without redirects.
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
