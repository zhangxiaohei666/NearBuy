package com.nearbuy.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.nearbuy.dto.LoginFormDTO;
import com.nearbuy.dto.Result;
import com.nearbuy.entity.User;

/**
 * <p>
 *  服务
 * </p>
 *
 * @since 2021-12-22
 */
public interface IUserService extends IService<User> {

    Result sendDuanxin(String phone
                      //,HttpSession session
                       );

    Result sendLogin(LoginFormDTO loginForm);

    Result sign();
}


