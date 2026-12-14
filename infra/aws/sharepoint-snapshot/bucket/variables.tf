variable "region" {
  description = "AWS region."
  type        = string
  default     = "eu-central-1"
}

variable "cost_tag" {
  description = "Value of the Project tag on every resource (budget filter in infra/aws/budget.tf)."
  type        = string
  default     = "agent-box"
}
