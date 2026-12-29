# Everything here is meant to cost 0. If Oracle ever counts a single unit of money, you get a mail.
resource "oci_budget_budget" "zero" {
  compartment_id = var.tenancy_ocid
  amount         = 1
  reset_period   = "MONTHLY"
  target_type    = "COMPARTMENT"
  targets        = [var.tenancy_ocid]
  display_name   = "forgetops-must-be-free"
  description    = "ForgetOps runs on Always Free; any cost is a mistake"
}

resource "oci_budget_alert_rule" "anything" {
  budget_id      = oci_budget_budget.zero.id
  type           = "ACTUAL"
  threshold      = 1
  threshold_type = "PERCENTAGE"
  recipients     = var.alert_email
  display_name   = "anything-at-all"
  message        = "The ForgetOps project was meant to be free, but Oracle has counted a cost. Look at Billing > Cost Analysis."
}
