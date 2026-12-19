import { FORM_CONTROL_TAGS, hasPrivateMarker } from './dom'

const SENSITIVE_AUTOCOMPLETE_RE =
  /\b(current-password|new-password|one-time-code|cc-[a-z-]+|transaction-[a-z-]+)\b/i

const SENSITIVE_TOKEN_RE =
  /(?:^|[^a-z0-9])(password|passwd|pwd|passcode|pin|otp|totp|mfa|2fa|captcha|verifycode|verificationcode|authcode|securitycode|login|signin|credential|privatekey|secret|token|apikey|accesskey|appsecret|refreshtoken|idtoken|sessionid|jwt|bearer|cookie|signature|payment|paypwd|cardno|cardnumber|bankcard|bankaccount|creditcard|debitcard|cvv|cvc|csc|iban|swift|routingnumber|idcard|idnumber|identitycard|ssn|passport|telephone|phone|mobile|email|socialsecurity|salary|wage|payroll|private|confidential)(?:$|[^a-z0-9])/i

const SENSITIVE_CN_RE =
  /(密码|口令|登录|登陆|验证码|动态码|校验码|安全码|密钥|秘钥|私钥|令牌|凭证|凭据|支付(?!状态|方式)|付款密码|交易密码|付款卡|收款卡|付款账号|收款账号|银行卡|信用卡|借记卡|卡号|银行账号|开户账号|手机号|联系电话|电话号码|电子邮箱|身份证|证件号|护照|社保号|薪资|工资|薪酬|底薪|隐私|私密|机密)/

const SENSITIVE_FORM_CONTAINER_RE =
  /\b(login|signin|sign-in|passport|auth-form|login-form|payment-form|checkout-form|cashier)\b|(用户登录|账号登录|扫码登录|修改密码|重置密码|找回密码|收银台|支付确认|密码验证|绑定银行卡)/i

function splitIdentifierTokens(value: string): string {
  return value
    .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
    .replace(/[_\-./:]+/g, ' ')
    .toLowerCase()
}

export function matchesSensitiveDescriptor(descriptor: string): boolean {
  if (!descriptor) return false
  if (SENSITIVE_CN_RE.test(descriptor)) return true
  const expanded = splitIdentifierTokens(descriptor)
  const compact = expanded.replace(/\s+/g, '')
  return SENSITIVE_TOKEN_RE.test(expanded) || SENSITIVE_TOKEN_RE.test(compact)
}

export function isSensitiveContainer(el: Element): boolean {
  const form = el.closest('form, .login-form, .payment-form, [data-form-type]')
  if (!form) return false
  const meta = [
    form.getAttribute('id') || '',
    form.getAttribute('name') || '',
    typeof form.className === 'string' ? form.className : '',
    form.getAttribute('action') || '',
    form.getAttribute('aria-label') || '',
    form.getAttribute('data-form-type') || '',
  ].join(' ')
  if (SENSITIVE_FORM_CONTAINER_RE.test(meta)) return true

  if (form.tagName === 'FORM') {
    const pwd = form.querySelector('input[type="password"], .el-input--password, .ant-input-password')
    if (pwd) {
      const inputs = form.querySelectorAll('input:not([type="hidden"]), select, textarea')
      if (inputs.length <= 6) return true
    }
  }
  return false
}

export function isSensitiveFieldControl(control: Element, label: string): boolean {
  if (hasPrivateMarker(control)) return true
  if (isSensitiveContainer(control)) return true

  const inputEl =
    FORM_CONTROL_TAGS.has(control.tagName)
      ? control
      : control.querySelector('input, textarea, select')

  const checkEls = inputEl && inputEl !== control ? [control, inputEl] : [control]
  for (const el of checkEls) {
    const type = (el.getAttribute('type') || (el as HTMLInputElement).type || '').toLowerCase()
    if (type === 'password' || type === 'hidden' || type === 'file') return true
    if (
      el.classList.contains('el-input--password') ||
      el.classList.contains('ant-input-password') ||
      el.closest('.el-input--password, .ant-input-password')
    ) {
      return true
    }
    const auto = el.getAttribute('autocomplete') || ''
    if (SENSITIVE_AUTOCOMPLETE_RE.test(auto)) return true

    const attrs = [
      el.getAttribute('name') || '',
      el.getAttribute('id') || '',
      el.getAttribute('aria-label') || '',
      el.getAttribute('placeholder') || '',
      el.getAttribute('data-field') || '',
      el.getAttribute('lay-filter') || '',
    ].join(' ')
    if (matchesSensitiveDescriptor(attrs)) return true
  }

  if (matchesSensitiveDescriptor(label)) return true
  return false
}
