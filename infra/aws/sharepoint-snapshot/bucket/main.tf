data "aws_caller_identity" "current" {}

resource "aws_s3_bucket" "snapshot" {
  bucket = "tfc-sharepoint-snapshot-${data.aws_caller_identity.current.account_id}"

  # The archives are the off-site copy: never destroy by accident.
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_s3_bucket_public_access_block" "snapshot" {
  bucket                  = aws_s3_bucket.snapshot.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_server_side_encryption_configuration" "snapshot" {
  bucket = aws_s3_bucket.snapshot.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_versioning" "snapshot" {
  bucket = aws_s3_bucket.snapshot.id

  versioning_configuration {
    status = "Enabled"
  }
}

# Current archives never expire. Incomplete multipart uploads are aborted;
# archives go to Deep Archive after 90 days (time to finish the downloads
# first). Noncurrent versions (overwritten by a re-run) of archives go to Deep
# Archive after 30 days; those of everything else (job.log, manifest, seed)
# expire after 30 days.
resource "aws_s3_bucket_lifecycle_configuration" "snapshot" {
  bucket = aws_s3_bucket.snapshot.id

  # Versioning must be on before the lifecycle rules are applied.
  depends_on = [aws_s3_bucket_versioning.snapshot]

  rule {
    id     = "abort-incomplete-multipart"
    status = "Enabled"

    filter {}

    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }

  rule {
    id     = "archives-to-deep-archive"
    status = "Enabled"

    filter {
      prefix = "archives/"
    }

    transition {
      days          = 90
      storage_class = "DEEP_ARCHIVE"
    }
  }

  rule {
    id     = "archives-noncurrent-to-deep-archive"
    status = "Enabled"

    filter {
      prefix = "archives/"
    }

    noncurrent_version_transition {
      noncurrent_days = 30
      storage_class   = "DEEP_ARCHIVE"
    }
  }

  # Prefix filters can't exclude, so list the other prefixes. Everything the
  # job writes outside archives/ is job.log, manifest.json and seed/.
  rule {
    id     = "other-noncurrent-expire"
    status = "Enabled"

    filter {
      prefix = "seed/"
    }

    noncurrent_version_expiration {
      noncurrent_days = 30
    }
  }

  rule {
    id     = "job-log-noncurrent-expire"
    status = "Enabled"

    filter {
      prefix = "job.log"
    }

    noncurrent_version_expiration {
      noncurrent_days = 30
    }
  }

  rule {
    id     = "manifest-noncurrent-expire"
    status = "Enabled"

    filter {
      prefix = "manifest.json"
    }

    noncurrent_version_expiration {
      noncurrent_days = 30
    }
  }
}
