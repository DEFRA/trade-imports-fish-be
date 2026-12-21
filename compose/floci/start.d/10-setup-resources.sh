#!/bin/bash

set -e

endpoint_url=http://127.0.0.1:4566
aws --endpoint-url="$endpoint_url" s3api head-bucket --bucket trade-imports-fish-documents 2>/dev/null ||
  aws --endpoint-url="$endpoint_url" s3 mb s3://trade-imports-fish-documents
