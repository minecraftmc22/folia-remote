import AVFoundation
import SwiftUI

/** 二维码扫描：AVFoundation 元数据识别，读到第一个 QR 就回调并停帧。 */
struct QrScanner: UIViewRepresentable {
    var onFound: (String) -> Void

    final class Coordinator {}

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> ScannerView {
        let view = ScannerView()
        view.onFound = onFound
        view.start()
        return view
    }

    func updateUIView(_ uiView: ScannerView, context: Context) {
        uiView.onFound = onFound
    }

    static func dismantleUIView(_ uiView: ScannerView, coordinator: Coordinator) {
        uiView.stop()
    }

    final class ScannerView: UIView {
        var onFound: ((String) -> Void)?
        private let session = AVCaptureSession()
        private let queue = DispatchQueue(label: "folia.remote.qr")
        private var running = false

        override static var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }

        func start() {
            guard !running, let device = AVCaptureDevice.default(for: .video) else { return }
            session.beginConfiguration()
            session.sessionPreset = .high
            guard let input = try? AVCaptureDeviceInput(device: device),
                  session.canAddInput(input),
                  let output = AVCaptureMetadataOutput(),
                  session.canAddOutput(output) else {
                session.commitConfiguration()
                return
            }
            session.addInput(input)
            session.addOutput(output)
            output.setMetadataObjectsDelegate(contextDelegate(), queue: queue)
            output.metadataObjectTypes = [.qr]
            session.commitConfiguration()
            running = true
            previewLayer.videoGravity = .resizeAspectFill
            queue.async { [session] in
                if !session.isRunning { session.startRunning() }
            }
        }

        func stop() {
            guard running else { return }
            running = false
            queue.async { [session] in
                if session.isRunning { session.stopRunning() }
            }
        }

        /// delegate 必须是 NSObject 且被强持有——挂在 output 上由系统 retain。
        private func contextDelegate() -> ScannerDelegate {
            if let existing = objc_getAssociatedObject(self, &Self.delegateKey) as? ScannerDelegate {
                return existing
            }
            let delegate = ScannerDelegate { [weak self] text in
                DispatchQueue.main.async { self?.onFound?(text) }
            }
            objc_setAssociatedObject(self, &Self.delegateKey, delegate, .OBJC_ASSOCIATION_RETAIN)
            return delegate
        }

        private static var delegateKey: UInt8 = 0
    }

    final class ScannerDelegate: NSObject, AVCaptureMetadataOutputObjectsDelegate {
        private let handler: (String) -> Void
        private var delivered = false

        init(handler: @escaping (String) -> Void) {
            self.handler = handler
        }

        func metadataOutput(_ output: AVCaptureMetadataOutput,
                            didOutput metadataObjects: [AVMetadataObject],
                            from connection: AVCaptureConnection) {
            guard !delivered else { return }
            guard let object = metadataObjects.compactMap({ $0 as? AVMetadataMachineReadableCodeObject }).first,
                  object.type == .qr,
                  let text = object.stringValue else { return }
            delivered = true
            handler(text)
        }
    }
}
