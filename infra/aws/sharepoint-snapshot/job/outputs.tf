output "instance_id" {
  description = "The job instance; it terminates itself when the job ends."
  value       = aws_instance.job.id
}
