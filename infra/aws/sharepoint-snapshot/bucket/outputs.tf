output "bucket_name" {
  description = "Pass to the job root as bucket_name."
  value       = aws_s3_bucket.snapshot.bucket
}
