<?php

declare(strict_types=1);

use ReachAI\Options;
use ReachAI\Protocol;
use ReachAI\ReachAI;
use ReachAI\ReachAIException;

return [
    'resources client signs chat, knowledge, prompts, and ReachStore endpoints' => static function (): void {
        $transport = new FakeTransport();
        $options = Options::fromArray([
            'registryUrl' => 'https://reachai.example.com',
            'projectCode' => 'orders',
            'baseUrl' => 'https://orders.example.com',
            'appKey' => 'rak_orders',
            'appSecret' => 'ras_secret',
        ]);
        $sdk = new ReachAI($options, ['transport' => $transport]);
        $resources = $sdk->resources();

        $transport->replies[] = [200, [
            'code' => 200,
            'data' => [
                'namespace' => ['customer', 'cust_1024'],
                'key' => 'preferences',
                'value' => ['tier' => 'gold'],
            ],
        ]];
        $saved = $resources->storePut(
            ['customer', 'cust_1024'],
            'preferences',
            ['tier' => 'gold'],
            ['indexText' => '黄金客户偏好', 'embeddingAlias' => 'bge_m3', 'ttlSeconds' => 3600]
        );
        same('preferences', $saved['key'], 'storePut key');

        $req = $transport->requests[0];
        same('POST', $req['method'], 'storePut method');
        same('https://reachai.example.com/api/project-resources/orders/store/put', $req['url'], 'storePut url');
        $expectedSig = Protocol::bodySignature(
            'POST',
            '/api/project-resources/orders/store/put',
            'orders',
            'rak_orders',
            $req['headers']['X-ReachAI-Timestamp'],
            $req['headers']['X-ReachAI-Nonce'],
            $req['body'],
            'ras_secret'
        );
        same($expectedSig, $req['headers']['X-ReachAI-Signature'], 'storePut HMAC signature');

        $transport->replies[] = [200, ['code' => 200, 'data' => ['found' => false, 'item' => null]]];
        same(null, $resources->storeGet(['customer', 'cust_1024'], 'missing'), 'storeGet missing returns null');

        $transport->replies[] = [200, ['code' => 200, 'data' => [
            ['docId' => 11, 'parentContext' => 'expanded paragraph', 'sectionPath' => '退货政策 > 时效'],
        ]]];
        $hits = $resources->searchKnowledge('faq_kb', '退货时效', 4, ['退货时效', '七天无理由退款'], 2);
        same(1, count($hits), 'searchKnowledge hit count');
        $kbJson = $transport->lastJson();
        same(['退货时效', '七天无理由退款'], $kbJson['queries'], 'searchKnowledge queries');
        same(2, $kbJson['contextWindowChunks'], 'searchKnowledge contextWindowChunks');
    },

    'workflow client signs POST and GET execution, checkpoint, and feedback endpoints' => static function (): void {
        $transport = new FakeTransport();
        $options = Options::fromArray([
            'registryUrl' => 'https://reachai.example.com',
            'projectCode' => 'orders',
            'baseUrl' => 'https://orders.example.com',
            'appKey' => 'rak_orders',
            'appSecret' => 'ras_secret',
        ]);
        $sdk = new ReachAI($options, ['transport' => $transport]);
        $workflows = $sdk->workflows();

        $transport->replies[] = [200, [
            'code' => 200,
            'data' => ['executionId' => 'exec_9001', 'status' => 'WAITING_INPUT', 'waiting' => true],
        ]];
        $runRes = $workflows->run('order_refund_flow', ['orderId' => 'ORD-1'], [
            'businessKey' => 'ORD-1',
            'interruptBefore' => ['human_review'],
        ]);
        same('WAITING_INPUT', $runRes['status'], 'workflow wait status');
        same(true, $runRes['waiting'], 'workflow waiting');
        same('exec_9001', $runRes['executionId'], 'workflow run executionId');

        $transport->replies[] = [200, [
            'code' => 200,
            'data' => ['items' => [['checkpointId' => 'cp_01', 'nodeId' => 'llm_draft']]],
        ]];
        $checkpoints = $workflows->listCheckpoints('exec_9001');
        same(1, count($checkpoints), 'listCheckpoints count');
        $getReq = $transport->requests[1];
        same('GET', $getReq['method'], 'listCheckpoints GET method');
        same('', $getReq['body'], 'listCheckpoints empty body');
        $expectedGetSig = Protocol::bodySignature(
            'GET',
            '/api/project-workflows/orders/executions/exec_9001/checkpoints',
            'orders',
            'rak_orders',
            $getReq['headers']['X-ReachAI-Timestamp'],
            $getReq['headers']['X-ReachAI-Nonce'],
            '',
            'ras_secret'
        );
        same($expectedGetSig, $getReq['headers']['X-ReachAI-Signature'], 'GET checkpoint signature');

        $transport->replies[] = [200, [
            'code' => 200,
            'data' => ['feedbackId' => 'wffb_php_1', 'key' => 'accuracy'],
        ]];
        $fb = $workflows->submitFeedback('exec_9001', [
            'key' => 'accuracy',
            'score' => 0.2,
            'comment' => '退货时效回答过短',
            'correction' => ['expectedAnswer' => '签收后 7 天内可申请无理由退货'],
        ]);
        same('wffb_php_1', $fb['feedbackId'], 'submitFeedback id');
        foreach (['listCheckpoints', 'listFeedback'] as $list) {
            $transport->replies[] = [200, ['code' => 200, 'data' => [['id' => 'legacy']]]];
            throws(ReachAIException::class, static function () use ($workflows, $list) {
                $workflows->$list('exec_9001');
            }, 'bare workflow list rejected');
        }

        throws(InvalidArgumentException::class, static function () use ($sdk) {
            $sdk->resources()->storeGet(['bad/../segment'], 'k1');
        }, 'storeGet rejects traversal segment');
    },
];
