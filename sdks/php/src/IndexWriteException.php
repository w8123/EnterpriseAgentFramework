<?php

declare(strict_types=1);

namespace ReachAI;

final class IndexWriteException extends ReachAIException
{
    public array $receipt;

    public function __construct(array $receipt)
    {
        parent::__construct('Business index write rejected or incomplete');
        $this->receipt = $receipt;
    }
}
