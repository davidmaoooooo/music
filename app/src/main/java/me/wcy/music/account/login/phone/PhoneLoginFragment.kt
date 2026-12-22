package me.wcy.music.account.login.phone

import android.app.Activity
import android.content.Intent
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import me.wcy.music.account.login.LoginRouteFragment
import me.wcy.music.account.login.web.WebLoginActivity
import me.wcy.music.account.service.UserService
import me.wcy.music.common.BaseMusicFragment
import me.wcy.music.consts.RoutePath
import me.wcy.music.databinding.FragmentPhoneLoginBinding
import me.wcy.router.annotation.Route
import top.wangchenyan.common.ext.showConfirmDialog
import top.wangchenyan.common.ext.viewBindings
import top.wangchenyan.common.utils.ToastUtils
import javax.inject.Inject

/**
 * Created by wangchenyan.top on 2024/1/3.
 */
@Route(RoutePath.PHONE_LOGIN)
@AndroidEntryPoint
class PhoneLoginFragment : BaseMusicFragment() {
    private val viewBinding by viewBindings<FragmentPhoneLoginBinding>()
    private val viewModel by viewModels<PhoneLoginViewModel>()

    @Inject
    lateinit var userService: UserService

    private val webLoginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            setResultAndFinish()
        }
    }

    override fun getRootView(): View {
        return viewBinding.root
    }

    override fun onLazyCreate() {
        super.onLazyCreate()

        initView()
        initDataObserver()
    }

    private fun initView() {
        val updateLoginBtnState = {
            viewBinding.btnLogin.isEnabled =
                viewBinding.etPhone.length() > 0 && viewBinding.etPhoneCode.length() > 0
        }
        viewBinding.etPhone.doAfterTextChanged {
            updateLoginBtnState()
        }
        viewBinding.etPhoneCode.doAfterTextChanged {
            updateLoginBtnState()
        }
        viewBinding.tvSendCode.setOnClickListener {
            val phone = viewBinding.etPhone.text?.toString()
            if (phone.isNullOrEmpty()) {
                ToastUtils.show("请输入手机号")
                return@setOnClickListener
            }
            lifecycleScope.launch {
                viewBinding.tvSendCode.isEnabled = false
                val res = viewModel.sendPhoneCode(phone)
                if (res.isSuccess().not()) {
                    viewBinding.tvSendCode.isEnabled = true
                    ToastUtils.show(res.msg.orEmpty().ifEmpty { "验证码发送失败" })
                }
            }
        }
        viewBinding.btnLogin.setOnClickListener {
            val phone = viewBinding.etPhone.text?.toString()
            if (phone.isNullOrEmpty()) {
                ToastUtils.show("请输入手机号")
                return@setOnClickListener
            }
            val code = viewBinding.etPhoneCode.text?.toString()
            if (code.isNullOrEmpty()) {
                ToastUtils.show("请输入手机验证码")
                return@setOnClickListener
            }
            lifecycleScope.launch {
                showLoading(false)
                val res = viewModel.phoneLogin(phone, code)
                dismissLoading()
                if (res.isSuccess()) {
                    ToastUtils.show("登录成功")
                    setResultAndFinish()
                } else if (res.code == -462 || res.code == 8821) {
                    activity?.showConfirmDialog(
                        title = "需要安全验证",
                        message = "当前登录触发了网易云安全验证，建议改用官方网页登录。",
                        confirmButton = "网页登录",
                        onCancelClick = {}
                    ) {
                        openWebLogin()
                    }
                } else {
                    ToastUtils.show(
                        res.msg.orEmpty().ifEmpty {
                            "登录失败，请更新服务端版本或稍后重试"
                        }
                    )
                }
            }
        }
        viewBinding.btnCookieLogin.setOnClickListener {
            val cookie = viewBinding.etCookie.text?.toString()?.trim().orEmpty()
            if (cookie.isEmpty()) {
                ToastUtils.show("请先粘贴 Cookie")
                return@setOnClickListener
            }
            lifecycleScope.launch {
                showLoading(false)
                val res = userService.login(cookie)
                dismissLoading()
                if (res.isSuccessWithData()) {
                    ToastUtils.show("登录成功")
                    setResultAndFinish()
                } else {
                    ToastUtils.show(res.msg.orEmpty().ifEmpty { "Cookie 登录失败，请检查 Cookie 是否有效" })
                }
            }
        }
        viewBinding.tvQrcodeLogin.setOnClickListener {
            activity?.apply {
                setResult(LoginRouteFragment.RESULT_SWITCH_QRCODE)
                finish()
            }
        }
        viewBinding.tvWebLogin.setOnClickListener {
            openWebLogin()
        }
    }

    private fun openWebLogin() {
        webLoginLauncher.launch(Intent(requireContext(), WebLoginActivity::class.java))
    }

    private fun initDataObserver() {
        lifecycleScope.launch {
            viewModel.sendPhoneCodeCountdown.collectLatest { sendPhoneCodeCountdown ->
                if (sendPhoneCodeCountdown > 0) {
                    viewBinding.tvSendCode.isEnabled = false
                    viewBinding.tvSendCode.text = "${sendPhoneCodeCountdown}秒后重发"
                } else {
                    viewBinding.tvSendCode.isEnabled = true
                    viewBinding.tvSendCode.text = "获取验证码"
                }
            }
        }
    }
}
