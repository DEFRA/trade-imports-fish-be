#!/bin/bash

endpoint_url=http://127.0.0.1:4566

echo "[INIT SCRIPT] Starting LocalStack setup" >&2

export AWS_REGION=eu-west-2
export AWS_DEFAULT_REGION=eu-west-2
export AWS_ACCESS_KEY_ID=test
export AWS_SECRET_ACCESS_KEY=test

echo "[INIT SCRIPT] Creating buckets" >&2

aws --endpoint-url=$endpoint_url s3 mb s3://cdp-uploader-quarantine || true
aws --endpoint-url=$endpoint_url s3 mb s3://trade-imports-fish-documents || true

echo "[INIT SCRIPT] Creating CDP Uploader session table" >&2

aws --endpoint-url=$endpoint_url dynamodb create-table \
  --table-name cdp-uploader-session \
  --attribute-definitions AttributeName=id,AttributeType=S \
  --key-schema AttributeName=id,KeyType=HASH \
  --billing-mode PAY_PER_REQUEST || true

echo "[INIT SCRIPT] Creating queues" >&2

# queues
aws --endpoint-url=$endpoint_url sqs create-queue --queue-name cdp-clamav-results || true
aws --endpoint-url=$endpoint_url sqs create-queue --queue-name cdp-uploader-scan-results-callback.fifo --attributes "{\"FifoQueue\":\"true\",\"ContentBasedDeduplication\": \"true\"}" || true

# test harness
aws --endpoint-url=$endpoint_url sqs create-queue --queue-name mock-clamav || true
aws --endpoint-url=$endpoint_url s3api put-bucket-notification-configuration --bucket cdp-uploader-quarantine --notification-configuration '{"QueueConfigurations": [{"QueueArn": "arn:aws:sqs:eu-west-2:000000000000:mock-clamav","Events": ["s3:ObjectCreated:*"]}]}' || true
aws --endpoint-url=$endpoint_url sqs create-queue --region $AWS_REGION --queue-name cdp-uploader-download-requests || true