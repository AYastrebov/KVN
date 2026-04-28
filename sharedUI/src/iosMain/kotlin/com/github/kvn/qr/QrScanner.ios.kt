@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.github.kvn.qr

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureMetadataOutput
import platform.AVFoundation.AVCaptureMetadataOutputObjectsDelegateProtocol
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMetadataMachineReadableCodeObject
import platform.AVFoundation.AVMetadataObjectTypeQRCode
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSError
import platform.UIKit.UIApplication
import platform.UIKit.UIButton
import platform.UIKit.UIButtonTypeSystem
import platform.UIKit.UIColor
import platform.UIKit.UIControlEventTouchUpInside
import platform.UIKit.UIControlStateNormal
import platform.UIKit.UIScreen
import platform.UIKit.UIViewController
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.resume

@Composable
actual fun rememberQrScanner(): QrScanner? = remember { IosQrScanner() }

private class IosQrScanner : QrScanner {
    override suspend fun scan(): String? = withContext(Dispatchers.Main) {
        val rootController = UIApplication.sharedApplication.keyWindow?.rootViewController
            ?: return@withContext null
        suspendCancellableCoroutine { cont ->
            val controller = QrScannerViewController { result ->
                if (cont.isActive) cont.resume(result)
            }
            rootController.presentViewController(controller, animated = true, completion = null)
        }
    }
}

private class QrScannerViewController(
    private val onResult: (String?) -> Unit,
) : UIViewController(nibName = null, bundle = null),
    AVCaptureMetadataOutputObjectsDelegateProtocol {

    private val session = AVCaptureSession()
    private var previewLayer: AVCaptureVideoPreviewLayer? = null
    private var resolved = false

    override fun viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor.blackColor

        val device = AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo)
            ?: return finish(null)

        val input: AVCaptureDeviceInput = memScoped {
            val errorVar = alloc<kotlinx.cinterop.ObjCObjectVar<NSError?>>()
            AVCaptureDeviceInput.deviceInputWithDevice(device, errorVar.ptr)
        } ?: return finish(null)

        if (!session.canAddInput(input)) return finish(null)
        session.addInput(input)

        val output = AVCaptureMetadataOutput()
        if (!session.canAddOutput(output)) return finish(null)
        session.addOutput(output)
        output.setMetadataObjectsDelegate(this, dispatch_get_main_queue())
        output.metadataObjectTypes = listOf(AVMetadataObjectTypeQRCode)

        val bounds = UIScreen.mainScreen.bounds
        val layer = AVCaptureVideoPreviewLayer(session = session).apply {
            videoGravity = AVLayerVideoGravityResizeAspectFill
            bounds.useContents { frame = CGRectMake(origin.x, origin.y, size.width, size.height) }
        }
        view.layer.addSublayer(layer)
        previewLayer = layer

        session.startRunning()

        val cancelButton = UIButton.buttonWithType(UIButtonTypeSystem).apply {
            setTitle("Cancel", forState = UIControlStateNormal)
            setTitleColor(UIColor.whiteColor, forState = UIControlStateNormal)
            setFrame(CGRectMake(20.0, 60.0, 100.0, 44.0))
            addTarget(
                target = this@QrScannerViewController,
                action = platform.objc.sel_registerName("cancelTapped"),
                forControlEvents = UIControlEventTouchUpInside,
            )
        }
        view.addSubview(cancelButton)
    }

    @ObjCAction
    fun cancelTapped() {
        finish(null)
    }

    override fun captureOutput(
        output: AVCaptureOutput,
        didOutputMetadataObjects: List<*>,
        fromConnection: AVCaptureConnection,
    ) {
        val first = didOutputMetadataObjects
            .filterIsInstance<AVMetadataMachineReadableCodeObject>()
            .firstOrNull()
            ?: return
        finish(first.stringValue)
    }

    private fun finish(value: String?) {
        if (resolved) return
        resolved = true
        if (session.isRunning()) session.stopRunning()
        dismissViewControllerAnimated(flag = true) {
            onResult(value)
        }
    }
}
