import Foundation
import UIKit
import WebKit
import Capacitor

/**
 * 学校统一身份认证（CAS）登录 —— iOS 实现
 *
 * 与 Android 端 CasLoginActivity 等价：
 * CAS 登录含滑块验证码，必须在完整浏览器环境里由用户手动完成，
 * 因此这里用一个 WKWebView 承载登录页，监听跳转到 /yb/ 且带 yb_uid 的瞬间，
 * 取回 yb_uid 与 JSESSIONID 交回 JS。
 */
@objc(CasLoginPlugin)
public class CasLoginPlugin: CAPPlugin, CAPBridgedPlugin {

    public let identifier = "CasLoginPlugin"
    public let jsName = "CasLogin"
    public let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "login", returnType: CAPPluginReturnPromise)
    ]

    private var pendingCall: CAPPluginCall?

    @objc func login(_ call: CAPPluginCall) {
        if pendingCall != nil {
            call.reject("已有登录窗口在进行中")
            return
        }
        pendingCall = call

        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            guard let host = self.bridge?.viewController else {
                call.reject("无法打开登录窗口")
                self.pendingCall = nil
                return
            }

            let vc = CasLoginWebViewController()
            vc.onFinish = { uid, cookie, error in
                self.finish(uid: uid, cookie: cookie, error: error)
            }
            let nav = UINavigationController(rootViewController: vc)
            nav.modalPresentationStyle = .fullScreen
            host.present(nav, animated: true)
        }
    }

    private func finish(uid: String?, cookie: String?, error: String?) {
        guard let call = pendingCall else { return }
        pendingCall = nil

        if let error = error, !error.isEmpty {
            call.reject(error)
            return
        }
        guard let uid = uid, let cookie = cookie else {
            call.reject("登录未完成")
            return
        }
        call.resolve(["uid": uid, "cookie": cookie])
    }
}

// MARK: - 承载登录页的 WebView

class CasLoginWebViewController: UIViewController, WKNavigationDelegate {

    var onFinish: ((String?, String?, String?) -> Void)?

    private var webView: WKWebView!
    private var finished = false

    private let entry = "http://2ndc.ahpu.edu.cn/login_ahpu.jsp"

    override func viewDidLoad() {
        super.viewDidLoad()

        title = "登录"
        view.backgroundColor = .systemBackground

        navigationItem.leftBarButtonItem = UIBarButtonItem(
            title: "关闭", style: .plain, target: self, action: #selector(closeSelf)
        )

        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        // 允许第三方 Cookie（CAS 跨域回跳需要）
        if #available(iOS 14.0, *) {
            config.defaultWebpagePreferences.allowsContentJavaScript = true
        }

        webView = WKWebView(frame: .zero, configuration: config)
        webView.navigationDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        webView.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(webView)

        NSLayoutConstraint.activate([
            webView.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            webView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            webView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            webView.bottomAnchor.constraint(equalTo: view.bottomAnchor)
        ])

        var req = URLRequest(url: URL(string: entry)!)
        req.setValue(
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 "
            + "(KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1",
            forHTTPHeaderField: "User-Agent"
        )
        webView.load(req)
    }

    // MARK: 导航拦截

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        check(webView.url?.absoluteString)
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        check(webView.url?.absoluteString)
    }

    func webView(
        _ webView: WKWebView,
        decidePolicyFor navigationAction: WKNavigationAction,
        decisionHandler: @escaping (WKNavigationActionPolicy) -> Void
    ) {
        if let url = navigationAction.request.url?.absoluteString, check(url) {
            decisionHandler(.cancel)
            return
        }
        decisionHandler(.allow)
    }

    /// 命中登录成功回调则回传结果；返回 true 表示已处理
    @discardableResult
    private func check(_ absolute: String?) -> Bool {
        guard !finished, let url = absolute, url.contains("yb_uid=") else { return false }
        guard let uid = query(url, "yb_uid") else { return false }

        finished = true

        webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
            guard let self = self else { return }
            let jsid = cookies.first {
                $0.name == "JSESSIONID" && $0.domain.contains("2ndc.ahpu.edu.cn")
            }
            DispatchQueue.main.async {
                if let c = jsid {
                    self.onFinish?(uid, "JSESSIONID=\(c.value)", nil)
                } else {
                    self.onFinish?(nil, nil, "未获取到登录会话，请重试")
                }
                self.dismiss(animated: true)
            }
        }
        return true
    }

    private func query(_ url: String, _ key: String) -> String? {
        guard let range = url.range(of: key + "=") else { return nil }
        let rest = url[range.upperBound...]
        let terminators: Set<Character> = ["&", "#", "?", "/"]
        var value = ""
        for ch in rest {
            if terminators.contains(ch) { break }
            value.append(ch)
        }
        return value.isEmpty ? nil : value
    }

    @objc private func closeSelf() {
        finished = true
        onFinish?(nil, nil, "已取消登录")
        dismiss(animated: true)
    }
}

// MARK: - 自定义 BridgeViewController，用于注册插件

class AppViewController: CAPBridgeViewController {
    override open func capacitorDidLoad() {
        bridge?.registerPluginInstance(CasLoginPlugin())
    }
}
