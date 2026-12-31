<?php

declare(strict_types=1);

namespace ReachAI;

/** @internal Resolve registry credentials on each request so rotations take effect. */
trait ResolvesProjectCredentials
{
    /** @var Options */
    private $options;
    /** @var Credentials|null */
    private $credentials;
    /** @var RegistryClient|null */
    private $registry;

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
}
